package com.bf.kitchen.print.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class PrintDispatchTenantTest {
    @Test
    void sameJobIdDoesNotShareOrReleaseAnotherTenantLock() {
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        var job = UUID.randomUUID();
        var locks = new PrintDispatchLockService();
        assertThat(locks.tryClaim(null, job, "counter")).isFalse();
        assertThat(locks.tryClaim(first, job, "first")).isTrue();
        assertThat(locks.tryClaim(second, job, "second")).isTrue();
        locks.release(second, job);
        assertThat(locks.tryClaim(first, job, "second")).isFalse();
        assertThat(locks.tryClaim(second, job, "third")).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void redisClaimAndReleaseUseTheSameScopedKey() {
        var redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var locks = new PrintDispatchLockService(redis);
        var job = UUID.randomUUID();
        for (var tenant : new UUID[] {UUID.randomUUID(), UUID.randomUUID()}) {
            String key = "print:job:lock:" + tenant + ":" + job;
            when(values.setIfAbsent(key, "device", Duration.ofSeconds(30))).thenReturn(true);
            assertThat(locks.tryClaim(tenant, job, "device")).isTrue();
            locks.release(tenant, job);
            verify(redis).delete(key);
        }
    }
}
