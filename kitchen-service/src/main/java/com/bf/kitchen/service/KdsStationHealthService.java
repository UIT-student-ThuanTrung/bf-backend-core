package com.bf.kitchen.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Theo dõi trạng thái online/offline của màn hình KDS theo từng khu vực (prepAreaId)
 * sử dụng Redis TTL key (đồng bộ pattern với TableLockService của table-service)
 * và có cơ chế fallback an toàn trong bộ nhớ khi Redis offline.
 */
@Service
@Slf4j
public class KdsStationHealthService {

    private static final String KEY_PREFIX = "kds:station:online:";

    private final StringRedisTemplate stringRedisTemplate;
    private final Map<String, Instant> localFallbackHeartbeats = new ConcurrentHashMap<>();

    @Value("${kitchen.kds.heartbeat-ttl-seconds:45}")
    private long heartbeatTtlSeconds = 45;

    @Value("${kitchen.redis.enabled:true}")
    private boolean redisEnabled = true;

    @Autowired
    public KdsStationHealthService(@Autowired(required = false) StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    public KdsStationHealthService() {
        this(null);
    }

    public Instant recordHeartbeat(UUID tenantId, UUID branchId, UUID prepAreaId, String deviceId, String status) {
        Instant now = Instant.now();
        if (tenantId == null || branchId == null || prepAreaId == null || deviceId == null || deviceId.isBlank()) {
            return now;
        }

        String normalizedDevice = deviceId.trim();
        String key = buildDeviceKey(tenantId, branchId, prepAreaId, normalizedDevice);
        boolean isOfflineSignal = "OFFLINE".equalsIgnoreCase(status) || "ERROR".equalsIgnoreCase(status);

        if (isOfflineSignal) {
            localFallbackHeartbeats.remove(key);
            if (redisEnabled && stringRedisTemplate != null) {
                try {
                    stringRedisTemplate.delete(key);
                } catch (Exception ex) {
                    log.warn("[KDS HEALTH] Redis offline while clearing heartbeat for {}: {}", key, ex.getMessage());
                }
            }
            log.warn("[KDS HEALTH] Station {} device {} reported {}", prepAreaId, normalizedDevice, status);
            return now;
        }

        localFallbackHeartbeats.put(key, now);
        if (redisEnabled && stringRedisTemplate != null) {
            try {
                stringRedisTemplate.opsForValue()
                        .set(key, now.toString(), Duration.ofSeconds(heartbeatTtlSeconds));
            } catch (Exception ex) {
                log.warn("[KDS HEALTH] Redis unavailable while saving heartbeat for {} (using local fallback): {}",
                        key, ex.getMessage());
            }
        }
        return now;
    }

    public boolean isStationOnline(UUID tenantId, UUID branchId, UUID prepAreaId) {
        return countActiveDevices(tenantId, branchId, prepAreaId) > 0;
    }

    public int countActiveDevices(UUID tenantId, UUID branchId, UUID prepAreaId) {
        if (tenantId == null || branchId == null || prepAreaId == null) {
            return 0;
        }
        String prefix = buildStationPrefix(tenantId, branchId, prepAreaId);

        if (redisEnabled && stringRedisTemplate != null) {
            try {
                Set<String> keys = stringRedisTemplate.keys(prefix + "*");
                if (keys != null && !keys.isEmpty()) {
                    return keys.size();
                }
            } catch (Exception ex) {
                log.debug("[KDS HEALTH] Redis read failed for prefix {}, falling back to local map: {}",
                        prefix, ex.getMessage());
            }
        }

        Instant cutoff = Instant.now().minusSeconds(heartbeatTtlSeconds);
        int count = 0;
        for (var entry : localFallbackHeartbeats.entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                if (entry.getValue().isAfter(cutoff)) {
                    count++;
                } else {
                    localFallbackHeartbeats.remove(entry.getKey());
                }
            }
        }
        return count;
    }

    public Instant getLastHeartbeatAt(UUID tenantId, UUID branchId, UUID prepAreaId) {
        if (tenantId == null || branchId == null || prepAreaId == null) {
            return null;
        }
        String prefix = buildStationPrefix(tenantId, branchId, prepAreaId);
        Instant latest = null;
        for (var entry : localFallbackHeartbeats.entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                if (latest == null || entry.getValue().isAfter(latest)) {
                    latest = entry.getValue();
                }
            }
        }
        return latest;
    }

    public void clearLocalHeartbeats() {
        localFallbackHeartbeats.clear();
    }

    private String buildStationPrefix(UUID tenantId, UUID branchId, UUID prepAreaId) {
        return KEY_PREFIX + tenantId + ":" + branchId + ":" + prepAreaId + ":";
    }

    private String buildDeviceKey(UUID tenantId, UUID branchId, UUID prepAreaId, String deviceId) {
        return buildStationPrefix(tenantId, branchId, prepAreaId) + deviceId;
    }
}
