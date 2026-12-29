package com.ruoyi.qicai;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import com.ruoyi.qicai.payment.WechatPayProperties;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class QicaiOperationsIT {
 JdbcTemplate jdbc;TransactionTemplate tx;QicaiCouponDistribution coupons;QicaiArrivalNoticeService arrival;QicaiWechatSubscriptionGateway gateway;long customer,warehouse;
 @BeforeEach void setup() {
  assertEquals("1",System.getenv("QICAI_ISOLATED_TEST"));String url=System.getenv("QICAI_DB_URL");assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:13319/qicai_acceptance?"));
  DriverManagerDataSource source=new DriverManagerDataSource(url,"root","");jdbc=new JdbcTemplate(source);tx=new TransactionTemplate(new DataSourceTransactionManager(source));
  assertEquals(java.nio.file.Paths.get(System.getenv("QICAI_RUNTIME"),"mysql").toAbsolutePath().normalize(),java.nio.file.Paths.get(jdbc.queryForObject("SELECT @@datadir",String.class)).toAbsolutePath().normalize());
  customer=tx.execute(s->{jdbc.update("INSERT INTO qc_customer(audience,auth_method,contact_name,contact_phone,status) VALUES('consumer','WECHAT','队列测试客户','13800001111','ACTIVE')");return jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);});
  warehouse=tx.execute(s->{jdbc.update("INSERT INTO qc_forward_warehouse(name,address,latitude,longitude,opening_hours,status) VALUES('隔离通知仓','隔离通知地址',32.1,118.8,'09:00-18:00','ACTIVE')");return jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);});
  coupons=new QicaiCouponDistribution(jdbc);gateway=mock(QicaiWechatSubscriptionGateway.class);when(gateway.configured()).thenReturn(true);
  WechatPayProperties properties=new WechatPayProperties();properties.setAppId("wx0000000000000000");arrival=new QicaiArrivalNoticeService(jdbc,gateway,properties);
  jdbc.update("UPDATE qc_arrival_notice_config SET enabled=1,template_id='isolated-template',warehouse_field='thing1',code_field='character_string2',hours_field='thing3',remark_field='thing4' WHERE id=1");
  jdbc.update("INSERT INTO qc_wechat_identity(customer_id,app_id,open_id) VALUES(?,'wx0000000000000000',?)",customer,"isolated-openid-"+customer);
 }
 @AfterEach void disable(){jdbc.update("UPDATE qc_arrival_notice_config SET enabled=0 WHERE id=1");}
 long rule() { return tx.execute(state->{
  jdbc.update("INSERT INTO qc_coupon(name,audience,threshold_amount,discount_amount,valid_from,valid_to,status) VALUES('isolated-auto','consumer',0,1,DATE_SUB(NOW(),INTERVAL 1 DAY),DATE_ADD(NOW(),INTERVAL 1 DAY),'ACTIVE')");
  long id=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);jdbc.update("INSERT INTO qc_coupon_registration_rule(coupon_id,enabled) VALUES(?,1)",id);return id;});
 }
 @Test void concurrentRegistrationOnlyGrantsOnce() throws Exception {
  long id=rule();ExecutorService pool=Executors.newFixedThreadPool(4);
  try {List<Future<?>> results=new ArrayList<>();for(int i=0;i<6;i++)results.add(pool.submit(()->tx.execute(s->{coupons.registered(customer);return null;})));for(Future<?> result:results)result.get(15,TimeUnit.SECONDS);}finally{pool.shutdownNow();}
  assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM qc_customer_coupon WHERE customer_id=? AND coupon_id=?",Integer.class,customer,id));
  assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM qc_coupon_notice n JOIN qc_customer_coupon c ON c.id=n.customer_coupon_id WHERE n.customer_id=? AND c.coupon_id=?",Integer.class,customer,id));
 }
 @Test void failedRegistrationRollsBackCouponAndNoticeTogether() {
  rule();assertThrows(IllegalStateException.class,()->tx.execute(s->{coupons.registered(customer);throw new IllegalStateException("rollback");}));
  assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qc_customer_registration WHERE customer_id=?",Integer.class,customer));
  assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qc_customer_coupon WHERE customer_id=?",Integer.class,customer));
  assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qc_coupon_notice WHERE customer_id=?",Integer.class,customer));
 }
 long order(boolean delivered,boolean subscribed) { return tx.execute(state->{
  String no="OPS"+UUID.randomUUID().toString().replace("-","");
  jdbc.update("INSERT INTO qc_order(order_no,customer_id,audience,status,payment_status,subtotal_amount,payable_amount,contact_name,contact_phone,delivery_address,idempotency_key) VALUES(?,?,'consumer',?,'NOT_REQUIRED',1,1,'test','13800001111','isolated',?)",no,customer,delivered?"COMPLETED":"ASSIGNED",no);
  long id=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
  jdbc.update("INSERT INTO qc_order_warehouse(order_id,warehouse_id,name,address,latitude,longitude,opening_hours,warehouse_version) SELECT ?,id,name,address,latitude,longitude,'old hours',version FROM qc_forward_warehouse WHERE id=?",id,warehouse);
  tx.execute(s->new QicaiPickupCode(jdbc).issue(id));
  jdbc.update("INSERT INTO qc_delivery_task(task_no,order_id,status) VALUES(?,?,?)",no,id,delivered?"DELIVERED":"ASSIGNED");
  if(subscribed)jdbc.update("INSERT INTO qc_arrival_subscription(order_id,customer_id,template_id) VALUES(?,?,'isolated-template')",id,customer);
  return id;});
 }
 @Test void onlySubscribedDeliveredOrdersAreQueuedAndSuccessIsNotRepeated() {
  long id=order(true,true),unsubscribed=order(true,false),inProgress=order(false,true);
  for(long value:new long[]{id,unsubscribed,inProgress,id})tx.execute(s->{arrival.enqueue(value);return null;});
  assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qc_arrival_notice_job WHERE order_id IN (?,?)",Integer.class,unsubscribed,inProgress));
  when(gateway.send(anyMap())).thenAnswer(inv->{Map<?,?> message=inv.getArgument(0);assertEquals("pages/buyer/delivery?id="+id,message.get("page"));Map<?,?> data=(Map<?,?>)message.get("data");assertEquals("09:00-18:00",((Map<?,?>)data.get("thing3")).get("value"));assertTrue(((Map<?,?>)data.get("character_string2")).get("value").toString().matches("[1-9][0-9]{5,9}"));return 0;});
  arrival.dispatch();arrival.dispatch();verify(gateway,times(1)).send(anyMap());assertEquals("SENT",jdbc.queryForObject("SELECT status FROM qc_arrival_notice_job WHERE order_id=?",String.class,id));
 }
 @Test void ambiguousProviderFailureDoesNotSendTwice() {
  long id=order(true,true);arrival.enqueue(id);when(gateway.send(anyMap())).thenReturn(-9002);
  arrival.dispatch();arrival.dispatch();verify(gateway,times(1)).send(anyMap());assertEquals("UNKNOWN",jdbc.queryForObject("SELECT status FROM qc_arrival_notice_job WHERE order_id=?",String.class,id));
 }
 @Test void numericPickupTemplateUsesTheOrderCodeWithoutConversion() {
  jdbc.update("UPDATE qc_arrival_notice_config SET warehouse_field='thing15',code_field='number3',hours_field='thing11',remark_field='',mini_state='trial' WHERE id=1");
  long id=order(true,false);
  Map<String,Object> consent=new HashMap<>();
  consent.put("accepted",true);consent.put("templateId","isolated-template");
  tx.execute(s->{arrival.subscribe(customer,id,consent);return null;});
  assertEquals(true,arrival.subscription(customer,id).get("subscribed"));
  String code=jdbc.queryForObject("SELECT code FROM qc_order_pickup_code WHERE order_id=?",String.class,id);
  when(gateway.send(anyMap())).thenAnswer(invocation->{
   Map<?,?> message=invocation.getArgument(0);
   assertEquals("trial",message.get("miniprogram_state"));
   Map<?,?> data=(Map<?,?>)message.get("data");
   assertEquals(3,data.size());
   assertEquals(Collections.singletonMap("value","隔离通知仓"),data.get("thing15"));
   assertEquals(Collections.singletonMap("value",code),data.get("number3"));
   assertEquals(Collections.singletonMap("value","09:00-18:00"),data.get("thing11"));
   return 0;
  });
  arrival.dispatch();arrival.dispatch();verify(gateway,times(1)).send(anyMap());
 }
 @Test void explicitTokenRejectionIsRetriedWithFreshToken() {
  long id=order(true,true);arrival.enqueue(id);when(gateway.send(anyMap())).thenReturn(42001,0);
  arrival.dispatch();verify(gateway).invalidateToken();assertEquals("WAITING",jdbc.queryForObject("SELECT status FROM qc_arrival_notice_job WHERE order_id=?",String.class,id));
  arrival.dispatch();assertEquals("SENT",jdbc.queryForObject("SELECT status FROM qc_arrival_notice_job WHERE order_id=?",String.class,id));
 }
 @Test void longBusinessHoursAreNotTruncatedIntoMisleadingTimes() {
  assertEquals("详见订单",QicaiArrivalNoticeService.shortText("周一至周五09:00-18:00，周六周日10:00-16:00","详见订单"));
  assertEquals("09:00-18:00",QicaiArrivalNoticeService.shortText("09:00-18:00","详见订单"));
 }
}
