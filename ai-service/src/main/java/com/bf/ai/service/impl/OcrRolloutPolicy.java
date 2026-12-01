package com.bf.ai.service.impl;

import com.bf.ai.config.OcrRolloutProperties;
import com.bf.ai.exception.OcrRolloutException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class OcrRolloutPolicy {

    private static final RedisScript<Long> TAKE_SLOT = RedisScript.of("""
            local count = tonumber(redis.call('GET', KEYS[1]) or '0')
            if count >= tonumber(ARGV[1]) then
                return 0
            end
            redis.call('INCR', KEYS[1])
            if count == 0 then
                redis.call('EXPIRE', KEYS[1], 172800)
            end
            return 1
            """, Long.class);

    private final OcrRolloutProperties policy;
    private final StringRedisTemplate redis;

    public OcrRolloutPolicy(OcrRolloutProperties policy, StringRedisTemplate redis) {
        this.policy = policy;
        this.redis = redis;
    }

    public void requireEnabled(UUID tenantId) {
        if (!policy.enabled() || !policy.allowAllTenants() && !policy.allowedTenants().contains(tenantId)) {
            throw new OcrRolloutException(403, "OCR_DISABLED", "OCR is disabled for this tenant");
        }
    }

    public void admit(UUID tenantId) {
        requireEnabled(tenantId);
        int limit = policy.dailyTenantLimit();
        if (limit == 0) {
            if (!policy.allowAllTenants()) {
                throw quotaUnavailable();
            }
            return;
        }
        String key = "bf:ai:bill-ocr:daily:" + tenantId + ":" + LocalDate.now(ZoneOffset.UTC);
        Long allowed;
        try {
            allowed = redis.execute(TAKE_SLOT, List.of(key), Integer.toString(limit));
        } catch (DataAccessException ex) {
            log.warn("OCR quota check failed for tenant {} ({})", tenantId, ex.getClass().getSimpleName());
            throw quotaUnavailable();
        }
        if (Long.valueOf(0).equals(allowed)) {
            throw new OcrRolloutException(429, "OCR_TENANT_LIMIT", "Daily OCR quota reached for this tenant");
        }
        if (!Long.valueOf(1).equals(allowed)) {
            throw quotaUnavailable();
        }
    }

    private OcrRolloutException quotaUnavailable() {
        return new OcrRolloutException(503, "OCR_QUOTA_UNAVAILABLE", "OCR quota is temporarily unavailable");
    }
}
