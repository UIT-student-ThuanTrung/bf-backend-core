package com.bf.ai.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bf.ai.config.OcrRolloutProperties;
import com.bf.ai.exception.OcrRolloutException;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;

class OcrRolloutPolicyTest {

    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    @Test
    void disabledAndNonPilotTenantsNeverTouchRedis() {
        var disabled = new OcrRolloutPolicy(new OcrRolloutProperties(false, true, Set.of(), 1), redis);
        var pilot = new OcrRolloutPolicy(new OcrRolloutProperties(true, false, Set.of(first), 1), redis);

        expectRejection(disabled, first, "OCR_DISABLED");
        expectRejection(pilot, second, "OCR_DISABLED");
        verifyNoInteractions(redis);
    }

    @Test
    void sharesDailyLimitAcrossInstancesAndKeepsTenantKeysSeparate() {
        var counts = new HashMap<String, Integer>();
        when(redis.<Long>execute(any(), anyList(), eq("1"))).thenAnswer(call -> {
            List<String> keys = call.getArgument(1);
            return counts.merge(keys.getFirst(), 1, Integer::sum) == 1 ? 1L : 0L;
        });
        var settings = new OcrRolloutProperties(true, false, Set.of(first, second), 1);
        var left = new OcrRolloutPolicy(settings, redis);
        var right = new OcrRolloutPolicy(settings, redis);

        left.admit(first);
        expectRejection(right, first, "OCR_TENANT_LIMIT");
        right.admit(second);
    }

    @Test
    void redisFailureOrUnlimitedPilotFailsClosed() {
        when(redis.<Long>execute(any(), anyList(), eq("1")))
                .thenThrow(new RedisConnectionFailureException("offline"));
        var pilot = new OcrRolloutPolicy(new OcrRolloutProperties(true, false, Set.of(first), 1), redis);
        var unlimited = new OcrRolloutPolicy(new OcrRolloutProperties(true, false, Set.of(first), 0), redis);

        expectRejection(pilot, first, "OCR_QUOTA_UNAVAILABLE");
        expectRejection(unlimited, first, "OCR_QUOTA_UNAVAILABLE");
    }

    private static void expectRejection(OcrRolloutPolicy policy, UUID tenant, String code) {
        assertThatThrownBy(() -> policy.admit(tenant))
                .isInstanceOfSatisfying(OcrRolloutException.class,
                        exception -> assertThat(exception.code()).isEqualTo(code));
    }
}
