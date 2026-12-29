package com.ruoyi.qicai;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import com.ruoyi.qicai.payment.*;
import com.wechat.pay.java.service.payments.model.Transaction;
import com.google.gson.Gson;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Disposable real MySQL verifies uniqueness, transactions, concurrency and payment transitions. */
class QicaiPickupCodeIT {
    JdbcTemplate jdbc;
    DataSourceTransactionManager manager;
    TransactionTemplate tx;
    QicaiPickupCode codes;
    long customer, warehouse;

    @BeforeEach void isolatedDatabase() {
        assertEquals("1", System.getenv("QICAI_ISOLATED_TEST"));
        String url=System.getenv("QICAI_DB_URL");
        assertNotNull(url); assertTrue(url.startsWith("jdbc:mysql://127.0.0.1:13319/qicai_acceptance?"));
        DriverManagerDataSource source=new DriverManagerDataSource(url,"root","");
        jdbc=new JdbcTemplate(source); manager=new DataSourceTransactionManager(source); tx=new TransactionTemplate(manager);
        assertEquals(java.nio.file.Paths.get(System.getenv("QICAI_RUNTIME"),"mysql").toAbsolutePath().normalize(), java.nio.file.Paths.get(jdbc.queryForObject("SELECT @@datadir",String.class)).toAbsolutePath().normalize());
        codes=new QicaiPickupCode(jdbc);
        customer=jdbc.queryForObject("SELECT id FROM qc_customer WHERE phone='13810101110'",Long.class);
        warehouse=jdbc.queryForObject("SELECT MIN(id) FROM qc_forward_warehouse",Long.class);
    }

    long order(String audience,String status,String payment) {
        String no="PC"+UUID.randomUUID().toString().replace("-","").substring(0,28);
        jdbc.update("INSERT INTO qc_order(order_no,customer_id,audience,status,payment_status,subtotal_amount,payable_amount,contact_name,contact_phone,delivery_address,idempotency_key) VALUES(?,?,?,?,?,1,1,'pickup-test','13810101110','pickup-test',?)",no,customer,audience,status,payment,no);
        long id=jdbc.queryForObject("SELECT id FROM qc_order WHERE order_no=?",Long.class,no);
        jdbc.update("INSERT INTO qc_order_warehouse(order_id,warehouse_id,name,address,latitude,longitude,warehouse_version) SELECT ?,id,name,address,latitude,longitude,version FROM qc_forward_warehouse WHERE id=?",id,warehouse);
        return id;
    }
    String issue(long id) { return tx.execute(state->codes.issue(id)); }
    Map<String,Object> read(long id) {
        Map<String,Object> row=jdbc.queryForMap("SELECT id,status,payment_status AS paymentStatus FROM qc_order WHERE id=?",id); codes.attach(row); return row;
    }

    @Test void issuesOnlySettledConsumerOrdersAndPersistsAcrossReadsAndRetries() {
        for (String payment:Arrays.asList("PAID","NOT_REQUIRED","NO_PAYMENT_REQUIRED")) {
            long id=order("consumer","PENDING_SHIPMENT",payment); String code=issue(id);
            assertTrue(code.matches("[1-9][0-9]{5}")); assertEquals(code,issue(id)); assertEquals(code,read(id).get("pickupCode"));
            jdbc.update("UPDATE qc_order SET status='COMPLETED' WHERE id=?",id);
            assertEquals(code,read(id).get("pickupCode")); assertEquals(true,read(id).get("pickupCodeValid"));
        }
        for(String payment:Arrays.asList("UNPAID","CLOSED","REFUND_REVIEW","REFUNDING","REFUNDED"))
            assertNull(issue(order("consumer","PENDING_PAYMENT",payment)));
        assertNull(issue(order("business","PENDING_SHIPMENT","PAID")));
        assertNull(issue(order("consumer","CANCELLED","NOT_REQUIRED")));
    }

    @Test void cancellationAndRefundHideValidityWithoutRecyclingTheCode() {
        long id=order("consumer","PENDING_SHIPMENT","PAID"); String code=issue(id);
        for(String payment:Arrays.asList("REFUND_REVIEW","REFUNDING","REFUNDED")) {
            jdbc.update("UPDATE qc_order SET payment_status=? WHERE id=?",payment,id);
            assertEquals(code,read(id).get("pickupCode")); assertEquals(false,read(id).get("pickupCodeValid"));
        }
        jdbc.update("UPDATE qc_order SET payment_status='PAID',status='CANCELLED' WHERE id=?",id);
        assertEquals(false,read(id).get("pickupCodeValid"));
    }

    @Test void databaseCollisionIsRetriedAndHistoryNeverSharesACode() {
        long first=order("consumer","PENDING_SHIPMENT","PAID"), second=order("consumer","PENDING_SHIPMENT","PAID");
        String taken=issue(first);
        QicaiPickupCode forced=spy(new QicaiPickupCode(jdbc));
        doReturn(taken).doCallRealMethod().when(forced).candidate(anyInt());
        String fresh=tx.execute(state->forced.issue(second));
        assertNotEquals(taken,fresh);assertEquals(2,jdbc.queryForObject("SELECT COUNT(*) FROM qc_order_pickup_code WHERE order_id IN (?,?)",Integer.class,first,second));
    }

    @Test void simultaneousSameOrderRequestsReturnOnePersistentCode() throws Exception {
        long id=order("consumer","PENDING_SHIPMENT","PAID"); ExecutorService pool=Executors.newFixedThreadPool(6);
        try {
            List<Future<String>> results=new ArrayList<>();
            for(int i=0;i<12;i++)results.add(pool.submit(()->issue(id)));
            Set<String> distinct=new HashSet<>(); for(Future<String> result:results)distinct.add(result.get(20,TimeUnit.SECONDS));
            assertEquals(1,distinct.size());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM qc_order_pickup_code WHERE order_id=?",Integer.class,id));
        } finally { pool.shutdownNow(); }
    }

    @Test void confirmedPaymentIssuesCodeExactlyOnceAndInvalidAmountsNeverDo() {
        long id=order("consumer","PENDING_PAYMENT","UNPAID"); assertNull(issue(id));
        String no=jdbc.queryForObject("SELECT order_no FROM qc_order WHERE id=?",String.class,id);
        jdbc.update("INSERT INTO qc_payment(order_id,out_trade_no,merchant_id,app_id,payer_open_id,amount_fen,status) VALUES(?,?,'testmerchant','wx0000000000000000','testopenid',100,'PENDING')",id,no);
        WechatPayProperties config=new WechatPayProperties();config.setEnabled(true);config.setAppId("wx0000000000000000");config.setMerchantId("testmerchant");
        WechatPaymentGateway gateway=mock(WechatPaymentGateway.class);
        WechatPaymentService payments=new WechatPaymentService(jdbc,config,gateway,manager,mock(QicaiWechatCodeService.class));payments.setPickupCodes(codes);
        String data="{\"out_trade_no\":\""+no+"\",\"mchid\":\"testmerchant\",\"appid\":\"wx0000000000000000\",\"trade_state\":\"SUCCESS\",\"trade_type\":\"JSAPI\",\"transaction_id\":\"TestPayment"+id+"\",\"success_time\":\"2026-11-10T10:00:00+08:00\",\"amount\":{\"total\":100,\"currency\":\"CNY\"},\"payer\":{\"openid\":\"testopenid\"}}";
        Transaction invalid=new Gson().fromJson(data.replace("\"total\":100","\"total\":1"),Transaction.class);
        when(gateway.parseNotification(anyString(),any())).thenReturn(invalid);
        assertThrows(QicaiApiException.class,()->payments.notifyPaid("synthetic",new MockHttpServletRequest()));
        assertNull(read(id).get("pickupCode"));assertEquals("UNPAID",read(id).get("paymentStatus"));
        Transaction paid=new Gson().fromJson(data,Transaction.class);when(gateway.parseNotification(anyString(),any())).thenReturn(paid);
        payments.notifyPaid("synthetic",new MockHttpServletRequest());String code=(String)read(id).get("pickupCode");assertNotNull(code);
        payments.notifyPaid("synthetic",new MockHttpServletRequest());assertEquals(code,read(id).get("pickupCode"));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM qc_order_pickup_code WHERE order_id=?",Integer.class,id));
    }

    @Test void rolledBackOrderTransactionCannotLeaveAPickupCode() {
        long id=order("consumer","PENDING_SHIPMENT","PAID");
        tx.execute(state->{ assertNotNull(codes.issue(id)); state.setRollbackOnly(); return null; });
        assertNull(read(id).get("pickupCode"));assertNotNull(issue(id));
    }
}
