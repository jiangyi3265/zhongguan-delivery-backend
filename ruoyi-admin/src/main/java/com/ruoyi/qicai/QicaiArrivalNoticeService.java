package com.ruoyi.qicai;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.scheduling.annotation.Scheduled;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.qicai.payment.WechatPayProperties;

@Service
public class QicaiArrivalNoticeService {
    private final JdbcTemplate jdbc;private final QicaiWechatSubscriptionGateway gateway;private final WechatPayProperties properties;
    public QicaiArrivalNoticeService(JdbcTemplate jdbc,QicaiWechatSubscriptionGateway gateway,WechatPayProperties properties){this.jdbc=jdbc;this.gateway=gateway;this.properties=properties;}
    public Map<String,Object> config() {
        Map<String,Object> result=jdbc.queryForMap("SELECT enabled,template_id AS templateId,warehouse_field AS warehouseField,code_field AS codeField,hours_field AS hoursField,remark_field AS remarkField,mini_state AS miniState,version FROM qc_arrival_notice_config WHERE id=1");
        result.put("enabled",((Number)result.get("enabled")).intValue()==1);result.put("credentialsReady",gateway.configured());return result;
    }
    public List<Map<String,Object>> recent() {return jdbc.queryForList("SELECT j.order_id AS orderId,o.order_no AS orderNo,j.status,j.attempts,j.last_error AS lastError,j.updated_at AS updatedAt FROM qc_arrival_notice_job j JOIN qc_order o ON o.id=j.order_id ORDER BY j.updated_at DESC,j.order_id DESC LIMIT 30");}
    @Transactional public Map<String,Object> save(Map<String,Object> body) {
        if(!(body.get("enabled") instanceof Boolean))throw bad("请选择通知开关");
        boolean enabled=Boolean.TRUE.equals(body.get("enabled"));
        String template=text(body,"templateId",128),warehouse=text(body,"warehouseField",40),code=text(body,"codeField",40),hours=text(body,"hoursField",40),remark=text(body,"remarkField",40),state=text(body,"miniState",16);
        if(!Arrays.asList("formal","trial","developer").contains(state))throw bad("请选择消息跳转版本");
        if(enabled || !template.isEmpty()) {
            if (!template.matches("[A-Za-z0-9_-]{10,128}") || !warehouse.matches("thing[1-9][0-9]*")
                    || !code.matches("(?:number|character_string)[1-9][0-9]*") || !hours.matches("thing[1-9][0-9]*")
                    || (!remark.isEmpty() && !remark.matches("thing[1-9][0-9]*"))) {
                throw bad("请按微信模板填写ID和字段：仓点、营业时间为thing，提货码为number或character_string");
            }
            Set<String> keys=new HashSet<>(Arrays.asList(warehouse,code,hours));if(keys.size()!=3 || (!remark.isEmpty() && !keys.add(remark)))throw bad("模板字段编号不能重复");
        }
        if(enabled && !gateway.configured())throw bad("服务器尚未配置小程序AppID或AppSecret");
        if(jdbc.update("UPDATE qc_arrival_notice_config SET enabled=?,template_id=?,warehouse_field=?,code_field=?,hours_field=?,remark_field=?,mini_state=?,version=version+1 WHERE id=1 AND version=?",enabled,template,warehouse,code,hours,remark,state,QicaiAuthService.number(body,"version",-1))!=1)throw new QicaiApiException(HttpStatus.CONFLICT,"通知设置已变化，请刷新后重试");
        Map<String,Object> result=config();QicaiBusinessAudit.record(jdbc,"admin",SecurityUtils.getUserId(),SecurityUtils.getUsername(),"SAVE_ARRIVAL_NOTICE","arrivalNotice",1L,null,result,null);return result;
    }
    public Map<String,Object> subscription(long customer,long order) {
        own(customer,order,false);Map<String,Object> c=config();Map<String,Object> result=new LinkedHashMap<>();
        result.put("enabled",Boolean.TRUE.equals(c.get("enabled")) && Boolean.TRUE.equals(c.get("credentialsReady")));result.put("templateId",Boolean.TRUE.equals(result.get("enabled"))?c.get("templateId"):"");
        result.put("subscribed",jdbc.queryForObject("SELECT COUNT(*) FROM qc_arrival_subscription WHERE order_id=? AND customer_id=? AND template_id=?",Long.class,order,customer,c.get("templateId"))>0);return result;
    }
    private void own(long customer,long order,boolean lock) {
        if(jdbc.queryForList("SELECT id FROM qc_order WHERE id=? AND customer_id=? AND audience='consumer' AND fulfillment_mode='DELIVERY' AND deleted=0 AND status<>'CANCELLED'"+(lock?" FOR UPDATE":""),order,customer).isEmpty())throw new QicaiApiException(HttpStatus.NOT_FOUND,"未找到可订阅的个人订单");
    }
    @Transactional public void subscribe(long customer,long order,Map<String,Object> body) {
        own(customer,order,true);Map<String,Object> c=config();
        if(!Boolean.TRUE.equals(c.get("enabled")) || !Boolean.TRUE.equals(c.get("credentialsReady")))throw bad("到仓微信提醒尚未开通");
        if(!Boolean.TRUE.equals(body.get("accepted")) || !Objects.equals(c.get("templateId"),body.get("templateId")))throw bad("请先同意微信订阅提醒");
        if(jdbc.queryForObject("SELECT COUNT(*) FROM qc_wechat_identity WHERE customer_id=? AND app_id=?",Long.class,customer,properties.getAppId())!=1)throw bad("请在微信小程序中使用微信账号订阅");
        jdbc.update("INSERT INTO qc_arrival_subscription(order_id,customer_id,template_id) VALUES(?,?,?) ON DUPLICATE KEY UPDATE template_id=VALUES(template_id),consented_at=NOW()",order,customer,c.get("templateId"));
        enqueue(order);
    }
    /** Only queues confirmed courier delivery; never customer receipt alone. */
    public void enqueue(long order) {
        jdbc.update("INSERT IGNORE INTO qc_arrival_notice_job(order_id) SELECT o.id FROM qc_order o JOIN qc_arrival_subscription s ON s.order_id=o.id WHERE o.id=? AND o.deleted=0 AND o.audience='consumer' AND o.payment_status IN ('PAID','NOT_REQUIRED','NO_PAYMENT_REQUIRED') AND EXISTS(SELECT 1 FROM qc_delivery_task d WHERE d.order_id=o.id AND d.status='DELIVERED') AND EXISTS(SELECT 1 FROM qc_order_pickup_code p WHERE p.order_id=o.id)",order);
    }
    static String shortText(Object value,String fallback) {String s=value==null?"":value.toString().trim();return s.isEmpty() || s.codePointCount(0,s.length())>20?fallback:s;}
    Map<String,Object> message(Map<String,Object> c,Map<String,Object> order) {
        Map<String,Object> data=new LinkedHashMap<>();
        data.put(c.get("warehouseField").toString(),Collections.singletonMap("value",shortText(order.get("warehouse"),"收货前置仓（详见订单）")));
        data.put(c.get("codeField").toString(),Collections.singletonMap("value",order.get("code")));
        data.put(c.get("hoursField").toString(),Collections.singletonMap("value",shortText(order.get("hours"),"营业时间请查看订单或联系仓点")));
        if(!c.get("remarkField").toString().isEmpty())data.put(c.get("remarkField").toString(),Collections.singletonMap("value","商品已到仓，请及时领取"));
        Map<String,Object> result=new LinkedHashMap<>();result.put("touser",order.get("openId"));result.put("template_id",c.get("templateId"));result.put("data",data);result.put("page","pages/buyer/delivery?id="+order.get("id"));result.put("miniprogram_state",c.get("miniState"));result.put("lang","zh_CN");return result;
    }
    @Scheduled(initialDelay=60000,fixedDelay=30000)
    public void dispatch() {
        Map<String,Object> c=config();if(!Boolean.TRUE.equals(c.get("enabled")) || !gateway.configured())return;
        jdbc.update("UPDATE qc_arrival_notice_job SET status='UNKNOWN',last_error='发送中断，结果待核实；为避免重复提醒未自动重发',updated_at=NOW() WHERE status='SENDING' AND updated_at<DATE_SUB(NOW(),INTERVAL 5 MINUTE)");
        List<Long> ids=jdbc.queryForList("SELECT order_id FROM qc_arrival_notice_job WHERE status='WAITING' AND attempts<3 ORDER BY created_at LIMIT 20",Long.class);
        for(Long id:ids) {
            if(jdbc.update("UPDATE qc_arrival_notice_job SET status='SENDING',attempts=attempts+1,updated_at=NOW() WHERE order_id=? AND status='WAITING'",id)!=1)continue;
            try {
                List<Map<String,Object>> rows=jdbc.queryForList("SELECT o.id,i.open_id AS openId,w.name AS warehouse,COALESCE(f.opening_hours,w.opening_hours) AS hours,p.code FROM qc_order o JOIN qc_arrival_subscription s ON s.order_id=o.id AND s.customer_id=o.customer_id JOIN qc_wechat_identity i ON i.customer_id=o.customer_id AND i.app_id=? JOIN qc_order_warehouse w ON w.order_id=o.id LEFT JOIN qc_forward_warehouse f ON f.id=w.warehouse_id JOIN qc_order_pickup_code p ON p.order_id=o.id WHERE o.id=? AND o.deleted=0 AND o.status<>'CANCELLED' AND o.payment_status IN ('PAID','NOT_REQUIRED','NO_PAYMENT_REQUIRED') AND s.template_id=? AND EXISTS(SELECT 1 FROM qc_delivery_task d WHERE d.order_id=o.id AND d.status='DELIVERED')",properties.getAppId(),id,c.get("templateId"));
                if(rows.isEmpty()){finish(id,"SKIPPED","订单、订阅模板或微信身份已变化");continue;}
                int code=gateway.send(message(c,rows.get(0)));
                if(code==0)finish(id,"SENT",null);
                else if(code==40001 || code==40014 || code==42001 || code==-1 || code==-9001) {
                    if(code==40001 || code==40014 || code==42001)gateway.invalidateToken();
                    int attempts=jdbc.queryForObject("SELECT attempts FROM qc_arrival_notice_job WHERE order_id=?",Integer.class,id);
                    finish(id,attempts<3?"WAITING":"FAILED","微信返回代码："+code);
                } else finish(id,code==-9002?"UNKNOWN":"FAILED",code==-9002?"发送结果未确认，为避免重复提醒未自动重发":"微信返回代码："+code);
            } catch(RuntimeException ex) {finish(id,"UNKNOWN","发送过程异常，请核查；未自动重复发送");}
        }
    }
    private void finish(long id,String status,String error){jdbc.update("UPDATE qc_arrival_notice_job SET status=?,last_error=?,updated_at=NOW() WHERE order_id=? AND status='SENDING'",status,error,id);}
    private static String text(Map<String,Object> body,String key,int max){String value=QicaiAuthService.nullable(body,key,max);return value==null?"":value;}
    private static QicaiApiException bad(String msg){return new QicaiApiException(HttpStatus.BAD_REQUEST,msg);}
}
