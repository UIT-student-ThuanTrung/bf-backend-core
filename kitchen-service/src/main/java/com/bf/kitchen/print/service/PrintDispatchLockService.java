package com.bf.kitchen.print.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Distributed lock bằng Redis TTL (đồng bộ pattern với TableLockService của table-service)
 * chống in trùng khi nhiều tab Web POS hoặc nhiều Local Print Bridge cùng nghe kênh /print-jobs.
 */
@Service
@Slf4j
public class PrintDispatchLockService {

    private static final String KEY_PREFIX = "print:job:lock:";

    private final StringRedisTemplate stringRedisTemplate;
    private final Map<String, LockEntry> localLocks = new ConcurrentHashMap<>();

    @Value("${kitchen.redis.enabled:true}")
    private boolean redisEnabled = true;

    @Value("${kitchen.print.claim-lock-ttl-seconds:30}")
    private long lockTtlSeconds = 30;

    private record LockEntry(String holder, Instant expiresAt) {}

    @Autowired
    public PrintDispatchLockService(@Autowired(required = false) StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    public PrintDispatchLockService() {
        this(null);
    }

    public boolean tryClaim(UUID tenantId, UUID jobId, String deviceId) {
        if (tenantId == null || jobId == null || deviceId == null || deviceId.isBlank()) {
            return false;
        }
        String key = KEY_PREFIX + tenantId + ":" + jobId;
        String holder = deviceId.trim();

        if (redisEnabled && stringRedisTemplate != null) {
            try {
                Boolean acquired = stringRedisTemplate.opsForValue()
                        .setIfAbsent(key, holder, Duration.ofSeconds(lockTtlSeconds));
                if (Boolean.TRUE.equals(acquired)) {
                    return true;
                }
                String current = stringRedisTemplate.opsForValue().get(key);
                if (holder.equals(current)) {
                    stringRedisTemplate.expire(key, Duration.ofSeconds(lockTtlSeconds));
                    return true;
                }
                return false;
            } catch (Exception ex) {
                log.warn("[PRINT LOCK] Redis unavailable for job {} (using local lock fallback): {}",
                        jobId, ex.getMessage());
            }
        }

        Instant now = Instant.now();
        LockEntry existing = localLocks.get(key);
        if (existing != null && existing.expiresAt().isAfter(now) && !holder.equals(existing.holder())) {
            return false;
        }
        localLocks.put(key, new LockEntry(holder, now.plusSeconds(lockTtlSeconds)));
        return true;
    }

    public void release(UUID tenantId, UUID jobId) {
        if (tenantId == null || jobId == null) {
            return;
        }
        String key = KEY_PREFIX + tenantId + ":" + jobId;
        localLocks.remove(key);
        if (redisEnabled && stringRedisTemplate != null) {
            try {
                stringRedisTemplate.delete(key);
            } catch (Exception ex) {
                log.debug("[PRINT LOCK] Redis delete failed for {}: {}", key, ex.getMessage());
            }
        }
    }

    public void clearLocalLocks() {
        localLocks.clear();
    }
}
