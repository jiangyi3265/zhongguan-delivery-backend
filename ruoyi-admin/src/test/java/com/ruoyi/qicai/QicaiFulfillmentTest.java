package com.ruoyi.qicai;

import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import com.ruoyi.qicai.payment.WechatPaymentService;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class QicaiFulfillmentTest {
    @TempDir Path temp;
    Map<String,Object> map(Object... values) { Map<String,Object> m=new HashMap<>();for(int i=0;i<values.length;i+=2)m.put((String)values[i],values[i+1]);return m; }
    QicaiAuthService.Principal customer(String audience) { return new QicaiAuthService.Principal("customer",1,audience); }

    @Test void consumerCannotOmitWarehouseEvenWhenNoWarehouseExists() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        QicaiApiException error=assertThrows(QicaiApiException.class,()->new QicaiWarehouseService(jdbc).select(customer("consumer"),new HashMap<>()));
        assertEquals("请选择前置仓",error.getMessage());
        verify(jdbc,never()).queryForObject(contains("COUNT(*)"),eq(Long.class));
    }
    @Test void businessOrdersDoNotRequireConsumerWarehouse() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        assertNull(new QicaiWarehouseService(jdbc).select(customer("business"),new HashMap<>()));
        verifyNoInteractions(jdbc);
    }
    @Test void existingConsumerOrderWithoutWarehouseCannotReachWechatPayment() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        com.ruoyi.qicai.payment.WechatPayProperties config=new com.ruoyi.qicai.payment.WechatPayProperties();config.setEnabled(true);
        com.ruoyi.qicai.payment.WechatPaymentGateway gateway=mock(com.ruoyi.qicai.payment.WechatPaymentGateway.class);
        PlatformTransactionManager manager=mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());
        when(jdbc.queryForList(startsWith("SELECT status FROM qc_customer"),eq(1L))).thenReturn(Collections.singletonList(map("status","ACTIVE")));
        when(jdbc.queryForList(startsWith("SELECT * FROM qc_order WHERE"),eq(7L),eq(1L))).thenReturn(Collections.singletonList(map("audience","consumer","payment_status","UNPAID","status","PENDING_PAYMENT")));
        when(jdbc.queryForObject(contains("qc_order_warehouse"),eq(Long.class),eq(7L))).thenReturn(0L);
        WechatPaymentService service=new WechatPaymentService(jdbc,config,gateway,manager,mock(QicaiWechatCodeService.class));
        assertEquals("请选择前置仓",assertThrows(QicaiApiException.class,()->service.prepay(customer("consumer"),7L)).getMessage());
        verifyNoInteractions(gateway);
        verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
    @Test void disabledAndStaleWarehouseSelectionsAreRejected() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);QicaiWarehouseService service=new QicaiWarehouseService(jdbc);
        Map<String,Object> input=map("forwardWarehouseId",4L,"forwardWarehouseVersion",1);
        assertThrows(QicaiApiException.class,()->service.select(customer("consumer"),input));
        when(jdbc.queryForList(contains("WHERE id=? AND status='ACTIVE'"),eq(4L))).thenReturn(Collections.singletonList(map("id",4L,"version",2)));
        assertTrue(assertThrows(QicaiApiException.class,()->service.select(customer("consumer"),input)).getMessage().contains("已更新"));
        input.put("forwardWarehouseVersion",2);assertEquals(4L,service.select(customer("consumer"),input).get("id"));
    }
    @Test void phoneReviewCodesAndExistingCodesRemainValid() {
        assertTrue(QicaiSalesService.validInviteCode("13812345678"));
        assertTrue(QicaiSalesService.validInviteCode("0123456789abcdef0123456789abcdef"));
        for(String invalid:Arrays.asList("1381234567","12812345678","138123456789","admin","' OR 1=1"))assertFalse(QicaiSalesService.validInviteCode(invalid));
    }
    @Test void duplicateSalesPhoneCodeCannotBeSaved() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        when(jdbc.queryForObject(contains("WHERE invite_code=?"),eq(Long.class),eq("13812345678"),eq(0L))).thenReturn(1L);
        QicaiSalesService service=new QicaiSalesService(jdbc,new BCryptPasswordEncoder());
        assertTrue(assertThrows(QicaiApiException.class,()->service.saveAccount(null,map("name","测试","status","0","inviteCode","13812345678"))).getMessage().contains("已被"));
        verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
    @Test void activePaidAndStaleOrdersCannotBeDeleted() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        QicaiService service=new QicaiService(jdbc,mock(QicaiAuthService.class),new BCryptPasswordEncoder(),mock(WechatPaymentService.class));
        for(Map<String,Object> order:Arrays.asList(map("status","IN_DELIVERY","payment_status","PAID","version",2),map("status","CANCELLED","payment_status","REFUND_PROCESSING","version",2),map("status","CANCELLED","payment_status","CLOSED","version",3))) {
            when(jdbc.queryForList(startsWith("SELECT status,payment_status,version"),eq(7L))).thenReturn(Collections.singletonList(order));
            assertThrows(QicaiApiException.class,()->service.deleteOrder(7L,2));
        }
        verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
    @Test void retentionOnlyQueuesEvidenceAfterThirtyDaysAndForDeliveredTasks() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);QicaiDeliveryRetention retention=new QicaiDeliveryRetention(jdbc,mock(PlatformTransactionManager.class));
        when(jdbc.queryForList(startsWith("SELECT id,status,pickup_proof_url"),eq(8L))).thenReturn(Collections.singletonList(map("id",8L,"status","DELIVERED","delivery_proof_url","/profile/qicai-proof/test.jpg")));
        when(jdbc.queryForObject(contains("delivered_at<=DATE_SUB"),eq(Long.class),eq(8L))).thenReturn(0L);
        retention.expire(8L);verify(jdbc,never()).update(anyString(),any(Object[].class));
        when(jdbc.queryForObject(contains("delivered_at<=DATE_SUB"),eq(Long.class),eq(8L))).thenReturn(1L);
        retention.expire(8L);
        verify(jdbc).update("INSERT IGNORE INTO qc_proof_purge_queue(file_name) VALUES(?)","/profile/qicai-proof/test.jpg");
        verify(jdbc).update("DELETE FROM qc_delivery_event WHERE delivery_id=?",8L);
        verify(jdbc,never()).update(contains("DELETE FROM qc_order"),any(Object[].class));
    }
    @Test void activeTaskNeverExpiresEvenIfIncorrectlyListedAsDue() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);QicaiDeliveryRetention retention=new QicaiDeliveryRetention(jdbc,mock(PlatformTransactionManager.class));
        when(jdbc.queryForList(startsWith("SELECT id,status,pickup_proof_url"),eq(8L))).thenReturn(Collections.singletonList(map("id",8L,"status","IN_DELIVERY")));
        retention.expire(8L);verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
    @Test void sharedPhotoIsNotDeletedWhileAnotherDeliveryStillReferencesIt() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);QicaiDeliveryRetention retention=new QicaiDeliveryRetention(jdbc,mock(PlatformTransactionManager.class));
        String file="/profile/qicai-proof/shared.jpg";
        when(jdbc.queryForObject(startsWith("SELECT (SELECT COUNT(*)"),eq(Long.class),eq(file),eq(file),eq(file))).thenReturn(1L);
        retention.purge(file);
        verify(jdbc,never()).update("DELETE FROM qc_upload WHERE file_name=?",file);
        verify(jdbc).update("DELETE FROM qc_proof_purge_queue WHERE file_name=?",file);
    }
    @Test void cleanupPathsCannotEscapeUploadStorageOrTargetDirectories() throws Exception {
        assertEquals(temp.resolve("qicai-proof/2026/11/test.jpg"),QicaiDeliveryRetention.safeProofPath(temp,"/profile/qicai-proof/2026/11/test.jpg"));
        Files.createDirectories(temp.resolve("upload/directory"));
        for(String path:Arrays.asList("/profile/qicai-proof/../../secret","/profile/avatar/a.png","/profile/upload/directory","/profile/upload/x%2ejpg","C:/secret","/profile/upload/a\\b"))
            assertThrows(IllegalArgumentException.class,()->QicaiDeliveryRetention.safeProofPath(temp,path));
    }
}
