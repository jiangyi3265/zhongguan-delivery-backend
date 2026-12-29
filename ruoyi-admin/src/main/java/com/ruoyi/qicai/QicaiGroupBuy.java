package com.ruoyi.qicai;

import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.qicai.payment.WechatPayProperties;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class QicaiGroupBuy {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String UNIT = "COALESCE((SELECT u.consumer_unit FROM qc_product_unit u WHERE u.product_id=qc_product.id),qc_product.unit)";
    private static final String FIELDS = "g.id AS campaignId,g.product_id AS productId,g.product_name AS name,g.sku,g.unit,g.group_price AS groupPrice,g.target_qty AS targetQty,g.cutoff*1000 AS cutoffAt,UNIX_TIMESTAMP()*1000 AS serverTime";
    private static final String LINK = " JOIN qc_group_campaign g ON g.id=m.campaign_id JOIN qc_group_round r ON r.campaign_id=m.campaign_id AND r.warehouse_id=m.warehouse_id ";
    private final JdbcTemplate db;
    private final QicaiStoreSettings settings;
    private final WechatPayProperties pay;
    private final QicaiProductMedia media;
    private final StringRedisTemplate redis;
    @Value("${qicai.wechat-pay.maintenance-enabled:true}") private boolean maintenance;

    public QicaiGroupBuy(JdbcTemplate db,QicaiStoreSettings settings,WechatPayProperties pay,QicaiProductMedia media,StringRedisTemplate redis) {
        this.db=db; this.settings=settings; this.pay=pay; this.media=media; this.redis=redis;
    }
    private static QicaiApiException conflict(String message) {return new QicaiApiException(HttpStatus.CONFLICT,message);}
    private static long number(Object n) { return ((Number)n).longValue(); }
    private static long positive(Object raw,String label,long max) {
        try {
            long value=Long.parseLong(String.valueOf(raw));
            if(value>0 && value<=max)return value;
        } catch(NumberFormatException ignored) {}
        throw new QicaiApiException(HttpStatus.BAD_REQUEST,"请填写有效的"+label);
    }
    public Map<String,Object> readSwitch() {
        Map<String,Object> config=db.queryForMap("SELECT enabled,version FROM qc_group_switch WHERE id=1");
        config.put("purchaseEnabled",settings.features().get("purchaseEnabled"));
        config.put("paymentsReady",pay.isEnabled() && maintenance);
        return config;
    }
    @Transactional
    public Map<String,Object> switchAll(Map<String,Object> body) {
        if(!(body.get("enabled") instanceof Boolean) || !(body.get("version") instanceof Integer))
            throw conflict("请刷新拼团开关");
        boolean enabled=(Boolean)body.get("enabled");
        if(enabled && (!pay.isEnabled() || !maintenance))throw conflict("请先启用微信支付及自动退款任务");
        Map<String,Object> before=db.queryForMap("SELECT enabled,version FROM qc_group_switch WHERE id=1 FOR UPDATE");
        if(db.update("UPDATE qc_group_switch SET enabled=?,version=version+1 WHERE id=1 AND version=?",enabled,body.get("version"))!=1)
            throw conflict("拼团开关已变化，请刷新");
        Map<String,Object> after=readSwitch();
        QicaiBusinessAudit.record(db,"admin",SecurityUtils.getUserId(),SecurityUtils.getUsername(),"SWITCH_GROUP_BUY","groupSwitch",1L,before,after,null);
        return after;
    }
    private void requireReady() {
        if(db.queryForObject("SELECT enabled FROM qc_group_switch WHERE id=1 FOR SHARE",Integer.class)!=1)
            throw conflict("拼团入口已关闭");
        if(!pay.isEnabled() || !maintenance) throw conflict("请先启用微信支付及自动退款任务");
    }

    private static final String PRODUCT_FIELDS = "SELECT qc_product.id,sku,COALESCE((SELECT consumer_name FROM qc_product_name n"
            +" WHERE n.product_id=qc_product.id),name) AS name,"+UNIT+" AS unit,"+QicaiService.MEMBER_PRICE_SQL+" AS memberPrice,stock"
            +" FROM qc_product WHERE deleted=0 AND status='ACTIVE'"+QicaiFoodCategoryService.VISIBLE;

    public Map<String,Object> options() {
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("warehouses",db.queryForList("SELECT id,name,district,address FROM qc_forward_warehouse WHERE status='ACTIVE' ORDER BY sort_order,id"));
        result.put("products",db.queryForList(PRODUCT_FIELDS+" AND "+QicaiService.MEMBER_PRICE_SQL+">0 ORDER BY sort_order,id"));
        result.put("occupied",db.queryForList("SELECT g.product_id AS productId,r.warehouse_id AS warehouseId FROM qc_group_campaign g"
                +" JOIN qc_group_round r ON r.campaign_id=g.id WHERE g.enabled=1 AND g.cutoff>UNIX_TIMESTAMP()"));
        return result;
    }

    // The new form always submits its explicit selection, including for "all".
    // The legacy single-product form omits warehouseIds and covers all active sites.
    private List<Long> warehouses(Map<String,Object> body,boolean batch) {
        List<Long> active=db.queryForList("SELECT id FROM qc_forward_warehouse WHERE status='ACTIVE' ORDER BY id FOR SHARE",Long.class);
        if(active.isEmpty()) throw conflict("请先启用前置仓");
        if(!batch && !body.containsKey("warehouseIds")) return active;
        Object ids=body.get("warehouseIds");
        if(!(ids instanceof List<?>) || ((List<?>)ids).isEmpty())throw conflict("请选择参与拼团的前置仓");
        Set<Long> selected=new TreeSet<>();
        for(Object raw:(List<?>)ids) {
            long id=positive(raw,"前置仓",Long.MAX_VALUE);
            if(!selected.add(id))throw conflict("请勿重复选择前置仓");
            if(!active.contains(id))throw conflict("所选前置仓已停用或不存在，请刷新后重选");
        }
        return new ArrayList<>(selected);
    }

    private static class Offer {
        final long target;
        final BigDecimal price;
        Offer(Map<?,?> row) {
            target=positive(row.get("targetQty"),"成团份数",99999999);
            String raw=String.valueOf(row.get("groupPrice"));
            if(!raw.matches("[0-9]{1,10}(\\.[0-9]{1,2})?") || new BigDecimal(raw).signum()<=0)
                throw conflict("拼团价必须大于零，最多两位小数");
            price=new BigDecimal(raw);
        }
    }

    @Transactional
    public Map<String,Object> create(Map<String,Object> body) {
        boolean batch=body.containsKey("items");
        Object items=batch?body.get("items"):Collections.singletonList(body);
        if(!(items instanceof List<?>) || ((List<?>)items).isEmpty())throw conflict("请至少选择一个活动商品");
        if(batch && body.containsKey("productId"))throw conflict("请使用一种商品选择方式");
        // Use a consistent product lock order regardless of the order in which the form was filled.
        SortedMap<Long,Offer> offers=new TreeMap<>();
        for(Object item:(List<?>)items) {
            if(!(item instanceof Map<?,?>))throw conflict("商品信息不完整");
            Map<?,?> row=(Map<?,?>)item;
            long product=positive(row.get("productId"),"商品",Long.MAX_VALUE);
            if(offers.put(product,new Offer(row))!=null)throw conflict("请勿重复选择同一商品");
        }
        String time=String.valueOf(body.get("cutoff"));
        if(!time.matches("([01][0-9]|2[0-3]):[0-5][0-9]"))throw conflict("请选择当天的截止时间");
        ZonedDateTime now=Instant.ofEpochSecond(db.queryForObject("SELECT UNIX_TIMESTAMP()",Long.class)).atZone(ZONE);
        long cutoff=now.toLocalDate().atTime(LocalTime.parse(time)).atZone(ZONE).toEpochSecond();
        if(cutoff<=now.toEpochSecond())throw conflict("请选择今天尚未到达的时间（北京时间）");
        List<Long> sites=warehouses(body,batch);
        List<Long> ids=new ArrayList<>();
        for(Map.Entry<Long,Offer> entry:offers.entrySet()){
            long product=entry.getKey();
            Offer offer=entry.getValue();
            List<Map<String,Object>> products=db.queryForList(PRODUCT_FIELDS+" AND qc_product.id=? FOR UPDATE",product);
            if(products.isEmpty())throw conflict("所选商品已下架或不可见，请刷新后重选");
            Map<String,Object> p=products.get(0);
            if(offer.price.compareTo((BigDecimal)p.get("memberPrice"))>0)throw conflict(p.get("sku")+" 的拼团价不能高于会员价");
            db.update("INSERT INTO qc_group_campaign(product_id,product_name,sku,unit,group_price,target_qty,cutoff) VALUES(?,?,?,?,?,?,?)",
                product,p.get("name"),p.get("sku"),p.get("unit"),offer.price,offer.target,cutoff);
            long id=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            db.batchUpdate("INSERT INTO qc_group_round(campaign_id,warehouse_id) VALUES(?,?)",sites,sites.size(),
                (statement,site)->{statement.setLong(1,id);statement.setLong(2,site);});
            change(id,true,null);
            ids.add(id);
        }
        if(cutoff<=db.queryForObject("SELECT UNIX_TIMESTAMP()",Long.class)) throw conflict("活动截止时间已过，请重新选择");
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("campaignId",ids.get(ids.size()-1));
        result.put("campaignIds",ids);
        return result;
    }
    @Transactional
    public Map<String,Object> toggle(long id,Map<String,Object> body) {
        if(!(body.get("enabled") instanceof Boolean))throw conflict("请选择启用状态");
        List<Long> products=db.queryForList("SELECT product_id FROM qc_group_campaign WHERE id=?",Long.class,id);
        if(products.isEmpty())throw conflict("活动不存在");
        db.queryForList("SELECT id FROM qc_product WHERE id=? FOR UPDATE",products.get(0));
        return change(id,(Boolean)body.get("enabled"),db.queryForMap("SELECT id,product_id,product_name,sku,unit,group_price,target_qty,cutoff,enabled FROM qc_group_campaign WHERE id=? FOR UPDATE",id));
    }
    private Map<String,Object> change(long id,boolean enabled,Map<String,Object> before) {
        if(enabled) {
            requireReady();
            List<Map<String,Object>> overlap=db.queryForList("SELECT b.sku,w.name FROM qc_group_campaign b"
                    +" JOIN qc_group_campaign a ON a.product_id=b.product_id AND a.id<>b.id"
                    +" JOIN qc_group_round rb ON rb.campaign_id=b.id"
                    +" JOIN qc_group_round ra ON ra.campaign_id=a.id AND ra.warehouse_id=rb.warehouse_id"
                    +" JOIN qc_forward_warehouse w ON w.id=rb.warehouse_id"
                    +" WHERE b.id=? AND a.enabled=1 AND a.cutoff>UNIX_TIMESTAMP() LIMIT 1 FOR SHARE",id);
            if(!overlap.isEmpty())throw conflict(overlap.get(0).get("sku")+" 在 "+overlap.get(0).get("name")+" 已有进行中的活动，请调整选项或暂停原活动");
        }
        if(db.update("UPDATE qc_group_campaign SET enabled=? WHERE id=? AND cutoff>UNIX_TIMESTAMP()",enabled,id)!=1)
            throw conflict("活动已结束");
        Map<String,Object> after=db.queryForMap("SELECT id,product_id,product_name,sku,unit,group_price,target_qty,cutoff,enabled FROM qc_group_campaign WHERE id=?",id);
        if(before==null)after.put("warehouseIds",db.queryForList("SELECT warehouse_id FROM qc_group_round WHERE campaign_id=? ORDER BY warehouse_id",Long.class,id));
        QicaiBusinessAudit.record(db,"admin",SecurityUtils.getUserId(),SecurityUtils.getUsername(),"SAVE_GROUP_BUY","groupBuy",id,before,after,null);
        return Collections.singletonMap("campaignId",id);
    }

    public List<Map<String,Object>> campaigns(int page) {
        return db.queryForList("SELECT "+FIELDS+",g.enabled,COALESCE(SUM(r.paid_qty),0) AS paidQty,SUM(r.state='WON') AS won,COUNT(*) AS warehouses"
            +" FROM qc_group_campaign g JOIN qc_group_round r ON r.campaign_id=g.id GROUP BY g.id ORDER BY g.id DESC LIMIT 20 OFFSET ?",(long)Math.max(0,page-1)*20);
    }
    public List<Map<String,Object>> rounds(long id) {
        boolean visible=canBrowse() && !db.queryForList("SELECT 1 FROM qc_product JOIN qc_group_campaign g ON g.product_id=qc_product.id"
                +CATALOG_ELIGIBLE+" AND g.id=? AND qc_product.stock>0",Integer.class,id).isEmpty();
        return db.queryForList("SELECT w.id AS warehouseId,w.name,w.district,r.paid_qty AS paidQty,r.state,"
            +"(? AND w.status='ACTIVE') AS canShare,UNIX_TIMESTAMP()*1000 AS serverTime,"
            +"COALESCE(SUM(IF(m.state='READY' AND o.payment_status='PAID' AND o.status='PENDING_SHIPMENT',m.quantity,0)),0) AS prepareQty,"
            +"COUNT(IF(o.status='PENDING_PAYMENT',1,NULL)) AS unpaid,COUNT(IF(o.payment_status='REFUNDING',1,NULL)) AS refunding,"
            +"COUNT(IF(o.payment_status='REFUNDED',1,NULL)) AS refunded,"
            +"COUNT(IF(f.status IN ('CLOSED','ABNORMAL') OR f.last_error IS NOT NULL,1,NULL)) AS issues"
            +" FROM qc_group_round r JOIN qc_forward_warehouse w ON w.id=r.warehouse_id"
            +" LEFT JOIN qc_group_order m ON m.campaign_id=r.campaign_id AND m.warehouse_id=r.warehouse_id"
            +" LEFT JOIN qc_order o ON o.id=m.order_id LEFT JOIN qc_refund f ON f.order_id=m.order_id"
            +" WHERE r.campaign_id=? GROUP BY w.id,w.status,r.paid_qty,r.state ORDER BY r.paid_qty DESC,w.sort_order,w.id",visible,id);
    }
    private static final String CATALOG_ELIGIBLE = " WHERE EXISTS(SELECT 1 FROM qc_group_switch WHERE id=1 AND enabled=1)"
        +" AND g.enabled=1 AND g.cutoff>UNIX_TIMESTAMP() AND qc_product.deleted=0 AND qc_product.status='ACTIVE'"
        +" AND g.unit="+UNIT+" AND g.group_price<="+QicaiService.MEMBER_PRICE_SQL+QicaiFoodCategoryService.VISIBLE;
    private static final String HAS_SITE = " AND EXISTS(SELECT 1 FROM qc_group_round sr JOIN qc_forward_warehouse sw ON sw.id=sr.warehouse_id"
        +" WHERE sr.campaign_id=g.id AND sw.status='ACTIVE')";
    private boolean canBrowse(){
        return pay.isEnabled() && maintenance && Boolean.TRUE.equals(settings.features().get("purchaseEnabled"));
    }

    // The storefront only needs a yes/no answer before the customer chooses a pickup point.
    public boolean available(){
        return canBrowse() && !db.queryForList("SELECT 1 FROM qc_product JOIN qc_group_campaign g ON g.product_id=qc_product.id"
                +CATALOG_ELIGIBLE+HAS_SITE+" LIMIT 1",Integer.class).isEmpty();
    }
    public List<Map<String,Object>> catalog(Long warehouse,Long campaign) {
        if(!canBrowse())return Collections.emptyList();
        // Older clients request a full list before choosing a site. Only universal offers belong there.
        String scope=warehouse==null ? HAS_SITE
                +" AND NOT EXISTS(SELECT 1 FROM qc_forward_warehouse w WHERE w.status='ACTIVE' AND NOT EXISTS"
                +" (SELECT 1 FROM qc_group_round allowed WHERE allowed.warehouse_id=w.id AND allowed.campaign_id=g.id))"
                : " AND EXISTS(SELECT 1 FROM qc_forward_warehouse w WHERE w.id=r.warehouse_id AND w.status='ACTIVE')";
        List<Map<String,Object>> rows=db.queryForList("SELECT "+FIELDS+",qc_product.id,qc_product.stock,"+QicaiService.MEMBER_PRICE_SQL+" AS memberPrice,"
            +"r.paid_qty AS paidQty,r.state,r.warehouse_id AS warehouseId FROM qc_product JOIN qc_group_campaign g ON g.product_id=qc_product.id"
            +" LEFT JOIN qc_group_round r ON r.campaign_id=g.id AND r.warehouse_id=?"
            +CATALOG_ELIGIBLE+" AND (? IS NULL OR g.id=?)"+scope
            +" ORDER BY g.cutoff,g.id",warehouse,campaign,campaign);
        if(warehouse!=null && !rows.isEmpty()) attachInvites(rows);
        media.attach(rows);
        return rows;
    }

    private static String inviteKey(long campaign,long warehouse) {
        return "qicai:group:invite:"+campaign+":"+warehouse;
    }

    // One public invitation per round, shared by all app instances until cutoff.
    private void attachInvites(List<Map<String,Object>> rows) {
        List<String> keys=new ArrayList<>(rows.size());
        for(Map<String,Object> row:rows)
            keys.add(inviteKey(number(row.get("campaignId")),number(row.get("warehouseId"))));
        List<String> codes=redis.opsForValue().multiGet(keys);
        for(int i=0;i<rows.size();i++) {
            Map<String,Object> row=rows.get(i);
            String code=codes==null?null:codes.get(i);
            if(code==null) {
                long ttl=number(row.get("cutoffAt"))-number(row.get("serverTime"));
                if(ttl<=0) continue;
                String candidate=UUID.randomUUID().toString().replace("-","");
                code=Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(keys.get(i),candidate,Duration.ofMillis(ttl)))
                        ? candidate : redis.opsForValue().get(keys.get(i));
            }
            if(code!=null)row.put("groupInviteCode",code);
        }
    }

    public void checkInvite(Map<String,Object> body) {
        if(!body.containsKey("groupInviteCode")) return;
        long campaign=positive(body.get("campaignId"),"拼团活动",Long.MAX_VALUE);
        long warehouse=positive(body.get("forwardWarehouseId"),"邀请前置仓",Long.MAX_VALUE);
        Object code=body.get("groupInviteCode");
        if(!(code instanceof String) || !((String)code).matches("[0-9a-f]{32}")
                || !code.equals(redis.opsForValue().get(inviteKey(campaign,warehouse))))
            throw conflict("邀请已失效或前置仓不一致，请重新打开好友的拼团邀请");
    }

    // Called under the product and warehouse locks. Store the immutable offer on the order.
    public BigDecimal quote(long id,long product,Map<String,Object> warehouse,String unit,BigDecimal regular,Map<String,Object> body) {
        requireReady();
        if(warehouse==null || body.get("customerCouponId")!=null || body.get("expectedUnitPrice")==null || body.get("expectedPayableAmount")==null)
            throw conflict("拼团仅限个人订单，需确认仓点和拼团价，不能叠加优惠券");
        List<BigDecimal> prices=db.queryForList("SELECT g.group_price FROM qc_group_campaign g JOIN qc_group_round r ON r.campaign_id=g.id"
            +" WHERE g.id=? AND g.product_id=? AND g.unit=? AND g.enabled=1 AND g.cutoff>UNIX_TIMESTAMP() AND g.group_price<=?"
            +" AND r.warehouse_id=? AND r.state<>'LOST' FOR SHARE",BigDecimal.class,id,product,unit,regular,warehouse.get("id"));
        if(prices.isEmpty()) throw conflict("所选仓点无法参加本次拼团，请刷新活动");
        return prices.get(0);
    }
    public void reserve(long id,long order,Object warehouse,int qty) {
        if(db.update("INSERT INTO qc_group_order(order_id,campaign_id,warehouse_id,quantity) SELECT ?,id,?,? FROM qc_group_campaign WHERE id=? AND enabled=1 AND cutoff>UNIX_TIMESTAMP()",order,warehouse,qty,id)!=1)
            throw conflict("拼团已截止");
    }
    public Long deadline(long order) {
        return db.queryForObject("SELECT MAX(g.cutoff) FROM qc_group_order m JOIN qc_group_campaign g ON g.id=m.campaign_id WHERE m.order_id=?",Long.class,order);
    }
    // Caller has locked the order and verified the WeChat trade, including amount and identity.
    public boolean paid(long order,long paidAt) {
        List<Map<String,Object>> rows=db.queryForList("SELECT m.*,g.target_qty,g.cutoff,r.state AS roundState FROM qc_group_order m"+LINK+" WHERE m.order_id=? FOR UPDATE",order);
        if(rows.isEmpty())return false;
        Map<String,Object> m=rows.get(0);
        boolean late=paidAt>=number(m.get("cutoff")) || "LOST".equals(m.get("roundState"));
        if(db.update("UPDATE qc_group_order SET state=? WHERE order_id=? AND state='RESERVED'",late?"LATE":"WAITING",order)!=1)
            throw conflict("参团支付状态异常");
        if(!late) {
            db.update("UPDATE qc_group_round SET state=IF(paid_qty+?>=?,'WON',state),paid_qty=paid_qty+? WHERE campaign_id=? AND warehouse_id=?",
                m.get("quantity"),m.get("target_qty"),m.get("quantity"),m.get("campaign_id"),m.get("warehouse_id"));
        }
        return true;
    }
    public void validateDestination(long order,Object warehouse) {
        if(!db.queryForList("SELECT order_id FROM qc_group_order WHERE order_id=? AND warehouse_id<>?",order,warehouse).isEmpty())
            throw conflict("拼团单只能配送至参团前置仓");
    }
    public void attach(List<Map<String,Object>> orders) {
        if(orders==null || orders.isEmpty())return;
        Map<Long,Map<String,Object>> byId=new HashMap<>();
        for(Map<String,Object> order:orders)byId.put(number(order.get("id")),order);
        for(Map<String,Object> info:db.queryForList("SELECT m.order_id AS orderId,m.campaign_id AS campaignId,m.warehouse_id AS warehouseId,m.state AS memberState,"
                +"g.target_qty AS targetQty,g.unit,g.cutoff*1000 AS cutoffAt,UNIX_TIMESTAMP()*1000 AS serverTime,r.paid_qty AS paidQty,r.state,f.status AS refundStatus"
                +" FROM qc_group_order m"+LINK+" LEFT JOIN qc_refund f ON f.order_id=m.order_id WHERE m.order_id IN ("+String.join(",",Collections.nCopies(byId.size(),"?"))+")",byId.keySet().toArray())) {
            Map<String,Object> order=byId.get(number(info.get("orderId")));
            order.put("groupBuy",info);
            if(order.get("paymentExpiresAt")!=null)order.put("paymentExpiresAt",Math.min(number(order.get("paymentExpiresAt")),number(info.get("cutoffAt"))));
        }
    }
}
