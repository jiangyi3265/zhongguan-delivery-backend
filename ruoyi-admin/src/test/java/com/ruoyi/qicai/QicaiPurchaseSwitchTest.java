package com.ruoyi.qicai;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import com.ruoyi.qicai.payment.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class QicaiPurchaseSwitchTest {
    @Test void absentAndLegacyConfigurationDefaultToClosed() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);QicaiStoreSettings settings=new QicaiStoreSettings(jdbc);
        assertEquals(false,settings.features().get("purchaseEnabled"));
        when(jdbc.queryForList(anyString(),eq(String.class),eq(20261027),anyString())).thenReturn(Collections.singletonList("{\"businessEntryVisible\":true,\"courierEntryVisible\":false,\"version\":8}"));
        assertEquals(false,settings.features().get("purchaseEnabled"));
        assertEquals(true,settings.features().get("businessEntryVisible"));
        assertThrows(QicaiApiException.class,settings::requirePurchaseEnabled);
    }
    @Test void onlyExplicitBooleanTrueOpensPurchasing() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);QicaiStoreSettings settings=new QicaiStoreSettings(jdbc);
        when(jdbc.queryForList(anyString(),eq(String.class),eq(20261027),anyString())).thenReturn(Collections.singletonList("{\"businessEntryVisible\":false,\"version\":1,\"purchaseEnabled\":true}"));
        assertTrue(settings.lockPurchaseEnabled());assertDoesNotThrow(settings::requirePurchaseEnabled);
        when(jdbc.queryForList(anyString(),eq(String.class),eq(20261027),anyString())).thenReturn(Collections.singletonList("{\"businessEntryVisible\":false,\"version\":1,\"purchaseEnabled\":\"true\"}"));
        assertThrows(QicaiApiException.class,settings::requirePurchaseEnabled);
    }
    @Test void closingBetweenInitialCheckAndPaymentTransactionBlocksProviderAndIntent() {
        JdbcTemplate jdbc=mock(JdbcTemplate.class);WechatPayProperties config=new WechatPayProperties();config.setEnabled(true);
        WechatPaymentGateway gateway=mock(WechatPaymentGateway.class);PlatformTransactionManager manager=mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new org.springframework.transaction.support.SimpleTransactionStatus());
        QicaiStoreSettings settings=mock(QicaiStoreSettings.class);when(settings.lockPurchaseEnabled()).thenReturn(false);
        WechatPaymentService service=new WechatPaymentService(jdbc,config,gateway,manager,mock(QicaiWechatCodeService.class));service.setStoreSettings(settings);
        assertEquals("商品详情与在线购买暂未开放",assertThrows(QicaiApiException.class,()->service.prepay(new QicaiAuthService.Principal("customer",1,"consumer"),7)).getMessage());
        verifyNoInteractions(gateway,jdbc);
    }
}
