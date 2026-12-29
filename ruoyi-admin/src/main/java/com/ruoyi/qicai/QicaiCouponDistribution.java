package com.ruoyi.qicai;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ruoyi.common.utils.SecurityUtils;

@Service
public class QicaiCouponDistribution {
    private final JdbcTemplate jdbc;
    public QicaiCouponDistribution(JdbcTemplate jdbc){this.jdbc=jdbc;}
    private static QicaiApiException bad(String s){return new QicaiApiException(HttpStatus.BAD_REQUEST,s);}
    private Map<String,Object> coupon(long id) {
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT id,audience FROM qc_coupon WHERE id=? AND deleted=0 AND status='ACTIVE' AND NOW() BETWEEN valid_from AND valid_to FOR UPDATE",id);
        if(rows.isEmpty())throw bad("优惠券未启用或不在有效期内");return rows.get(0);
    }
    public void notice(long customerId,long couponId) {
        jdbc.update("INSERT IGNORE INTO qc_coupon_notice(customer_coupon_id,customer_id) SELECT id,customer_id FROM qc_customer_coupon WHERE customer_id=? AND coupon_id=?",customerId,couponId);
    }
    private boolean grant(long customerId,long couponId) {
        if(jdbc.update("INSERT IGNORE INTO qc_customer_coupon(customer_id,coupon_id,status) VALUES(?,?,'AVAILABLE')",customerId,couponId)==0)return false;
        notice(customerId,couponId);return true;
    }
    @Transactional public Map<String,Object> distribute(long couponId,Map<String,Object> body) {
        String mode=QicaiAuthService.required(body,"mode",20);
        if("REGISTRATION".equals(mode))return rule(couponId,body);
        List<Long> ids;
        if("WAREHOUSE".equals(mode)) {
            long warehouse=QicaiAuthService.number(body,"warehouseId",0);
            if(warehouse<=0 || jdbc.queryForObject("SELECT COUNT(*) FROM qc_forward_warehouse WHERE id=?",Long.class,warehouse)!=1)throw bad("请选择前置仓");
            ids=jdbc.queryForList("SELECT DISTINCT c.id FROM qc_customer c JOIN qc_order o ON o.customer_id=c.id JOIN qc_order_warehouse w ON w.order_id=o.id WHERE c.deleted=0 AND c.status='ACTIVE' AND c.audience='consumer' AND o.deleted=0 AND o.status<>'CANCELLED' AND w.warehouse_id=? ORDER BY c.id LIMIT 10001",Long.class,warehouse);
        } else if("INDIVIDUAL".equals(mode)) {
            Object raw=body.get("customerIds");if(!(raw instanceof List) || ((List<?>)raw).isEmpty() || ((List<?>)raw).size()>500)throw bad("请填写1至500个客户序号");
            Set<Long> unique=new TreeSet<>();
            for(Object value:(List<?>)raw)try {long id=new java.math.BigDecimal(String.valueOf(value)).longValueExact();if(id<=0)throw new NumberFormatException();unique.add(id);}catch(RuntimeException ex){throw bad("客户序号无效");}
            ids=new ArrayList<>(unique);
        } else throw bad("发券方式无效");
        if(ids.size()>10000)throw bad("本次客户超过10000位，请分批发放");
        List<Map<String,Object>> customers=ids.isEmpty()?Collections.emptyList():jdbc.queryForList("SELECT id,audience FROM qc_customer WHERE id IN ("+String.join(",",Collections.nCopies(ids.size(),"?"))+") AND deleted=0 AND status='ACTIVE' AND (TRIM(COALESCE(contact_name,''))<>'' OR EXISTS(SELECT 1 FROM qc_order o WHERE o.customer_id=qc_customer.id AND o.deleted=0)) ORDER BY id FOR UPDATE",ids.toArray());
        Map<String,Object> c=coupon(couponId);int granted=0,eligible=0;
        for(Map<String,Object> customer:customers)if("all".equals(c.get("audience")) || c.get("audience").equals(customer.get("audience"))) {eligible++;if(grant(((Number)customer.get("id")).longValue(),couponId))granted++;}
        Map<String,Object> result=new LinkedHashMap<>();result.put("mode",mode);result.put("matched",ids.size());result.put("eligible",eligible);result.put("granted",granted);result.put("skipped",ids.size()-granted);
        QicaiBusinessAudit.record(jdbc,"admin",SecurityUtils.getUserId(),SecurityUtils.getUsername(),"DISTRIBUTE_COUPON","coupon",couponId,null,result,null);return result;
    }
    private Map<String,Object> rule(long couponId,Map<String,Object> body) {
        if(!(body.get("enabled") instanceof Boolean))throw bad("请选择是否启用注册自动派券");
        if(jdbc.queryForList("SELECT id FROM qc_coupon WHERE id=? AND deleted=0 FOR UPDATE",couponId).isEmpty())throw bad("优惠券不存在");
        boolean enabled=Boolean.TRUE.equals(body.get("enabled"));
        jdbc.update("INSERT INTO qc_coupon_registration_rule(coupon_id,enabled) VALUES(?,?) ON DUPLICATE KEY UPDATE enabled=VALUES(enabled),updated_at=NOW()",couponId,enabled);
        Map<String,Object> result=new LinkedHashMap<>();result.put("mode","REGISTRATION");result.put("enabled",enabled);
        QicaiBusinessAudit.record(jdbc,"admin",SecurityUtils.getUserId(),SecurityUtils.getUsername(),"COUPON_REGISTRATION_RULE","coupon",couponId,null,result,null);return result;
    }
    /** Invoked in the registration/profile transaction. Only the first completed identity gets the rule. */
    public void registered(long customerId) {
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT audience,status FROM qc_customer WHERE id=? AND deleted=0 AND TRIM(COALESCE(contact_name,''))<>'' AND TRIM(COALESCE(contact_phone,phone,''))<>'' FOR UPDATE",customerId);
        if(rows.isEmpty())return;
        if(jdbc.update("INSERT IGNORE INTO qc_customer_registration(customer_id) VALUES(?)",customerId)==0)return;
        String audience=String.valueOf(rows.get(0).get("audience"));
        // Pending enterprise registrations may own a coupon but still cannot use it until approved.
        List<Long> coupons=jdbc.queryForList("SELECT c.id FROM qc_coupon c JOIN qc_coupon_registration_rule r ON r.coupon_id=c.id WHERE r.enabled=1 AND c.status='ACTIVE' AND c.deleted=0 AND (c.audience='all' OR c.audience=?) AND NOW() BETWEEN c.valid_from AND c.valid_to ORDER BY c.id FOR UPDATE",Long.class,audience);
        for(Long couponId:coupons)grant(customerId,couponId);
    }
    public List<Map<String,Object>> unread(long customerId) {
        return jdbc.queryForList("SELECT n.customer_coupon_id AS id,c.name,c.discount_amount AS discountAmount,c.threshold_amount AS thresholdAmount,c.valid_to AS validTo FROM qc_coupon_notice n JOIN qc_customer_coupon cc ON cc.id=n.customer_coupon_id JOIN qc_coupon c ON c.id=cc.coupon_id WHERE n.customer_id=? AND n.read_at IS NULL AND cc.status='AVAILABLE' AND c.status='ACTIVE' AND c.deleted=0 AND NOW() BETWEEN c.valid_from AND c.valid_to ORDER BY n.customer_coupon_id LIMIT 50",customerId);
    }
    public void read(long customerId,long id) {jdbc.update("UPDATE qc_coupon_notice SET read_at=COALESCE(read_at,NOW()) WHERE customer_id=? AND customer_coupon_id=?",customerId,id);}
}
