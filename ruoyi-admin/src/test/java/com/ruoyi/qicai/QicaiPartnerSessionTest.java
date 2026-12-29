package com.ruoyi.qicai;

import java.util.Collections;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QicaiPartnerSessionTest {
    private final String token = String.join("", Collections.nCopies(64, "a"));
    private final String key = "qc:partner:session:" + QicaiAuthService.sha256(token);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final QicaiPartnerService partners = new QicaiPartnerService(jdbc,null,null,redis);

    @Test @SuppressWarnings("unchecked")
    void renewOnlyWhenCurrentAndBoundToEnabledAccount() {
        ValueOperations<String,String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(key)).thenReturn("77:3");
        when(jdbc.queryForList(anyString(),eq(Long.class),eq(77L),eq(3)))
                .thenReturn(Collections.singletonList(77L)).thenReturn(Collections.emptyList());
        when(redis.getExpire(key,TimeUnit.SECONDS)).thenReturn(15L);
        when(redis.expire(key,86400L,TimeUnit.SECONDS)).thenReturn(true);
        assertEquals(77L,partners.warehouse(token));
        assertThrows(QicaiApiException.class, () -> partners.warehouse(token));
        verify(redis,times(1)).expire(key,86400L,TimeUnit.SECONDS);
    }

    @Test @SuppressWarnings("unchecked")
    void concurrentLogoutCannotBeUndoneByARefresh() {
        ValueOperations<String,String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(key)).thenReturn("77:3");
        when(jdbc.queryForList(anyString(),eq(Long.class),eq(77L),eq(3))).thenReturn(Collections.singletonList(77L));
        when(redis.getExpire(key,TimeUnit.SECONDS)).thenReturn(10L);
        when(redis.expire(key,86400L,TimeUnit.SECONDS)).thenReturn(false);
        assertThrows(QicaiApiException.class, () -> partners.warehouse(token));
        verify(values).get(key);
        verifyNoMoreInteractions(values);
    }
}
