package com.bf.table.service;

import com.bf.table.dto.response.TableLockResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class TableLockService {

    private final StringRedisTemplate stringRedisTemplate;
    private final TableRealtimePublisher tableRealtimePublisher;

    @Value("${table.lock.ttl-seconds:60}")
    private long ttlSeconds;

    private String buildLockKey(UUID tenantId, UUID branchId, UUID tableId) {
        if (branchId != null) {
            return "table:lock:" + tenantId + ":" + branchId + ":" + tableId;
        }
        return "table:lock:" + tenantId + ":" + tableId;
    }

    public TableLockResponse acquireLock(UUID tableId, String lockedBy, UUID tenantId, UUID branchId) {
        if (tenantId == null || tableId == null || lockedBy == null) {
            return new TableLockResponse(tableId, false, null, 0L, "Thiếu tham số định danh giữ bàn");
        }

        String key = buildLockKey(tenantId, branchId, tableId);
        try {
            Boolean acquired = stringRedisTemplate.opsForValue()
                    .setIfAbsent(key, lockedBy, Duration.ofSeconds(ttlSeconds));

            if (Boolean.TRUE.equals(acquired)) {
                log.info("[TABLE LOCK] Acquired lock on table {} by '{}' (TTL: {}s)", tableId, lockedBy, ttlSeconds);
                tableRealtimePublisher.broadcastTableLocked(tenantId, branchId, tableId, lockedBy);
                return new TableLockResponse(tableId, true, lockedBy, ttlSeconds, "Giữ bàn thành công");
            }

            // Đã có người giữ, kiểm tra xem có phải chính nhân viên này đang giữ không để gia hạn (renew)
            String currentHolder = stringRedisTemplate.opsForValue().get(key);
            if (lockedBy.equals(currentHolder)) {
                stringRedisTemplate.expire(key, Duration.ofSeconds(ttlSeconds));
                log.debug("[TABLE LOCK] Renewed lock on table {} by '{}'", tableId, lockedBy);
                return new TableLockResponse(tableId, true, lockedBy, ttlSeconds, "Gia hạn giữ bàn thành công");
            }

            log.warn("[TABLE LOCK CONFLICT] Table {} is currently held by '{}' (Attempted by '{}')",
                    tableId, currentHolder, lockedBy);
            return new TableLockResponse(tableId, false, currentHolder, 0L,
                    "Bàn đang được thao tác bởi: " + currentHolder);

        } catch (Exception ex) {
            log.error("[TABLE LOCK ERROR] Redis error acquiring lock for table {}: {}", tableId, ex.getMessage());
            // Fallback an toàn nếu Redis gặp sự cố: Cho phép đi tiếp với cảnh báo
            return new TableLockResponse(tableId, true, lockedBy, ttlSeconds, "Giữ bàn tạm thời (Redis Offline Fallback)");
        }
    }

    public void releaseLock(UUID tableId, String lockedBy, UUID tenantId, UUID branchId) {
        if (tenantId == null || tableId == null) {
            return;
        }

        String key = buildLockKey(tenantId, branchId, tableId);
        try {
            String currentHolder = stringRedisTemplate.opsForValue().get(key);
            if (currentHolder == null) {
                return;
            }

            // Chỉ người đang giữ khóa (hoặc giải phóng không điều kiện) mới được mở khóa
            if (lockedBy == null || lockedBy.isBlank() || lockedBy.equals(currentHolder)) {
                stringRedisTemplate.delete(key);
                log.info("[TABLE LOCK] Released lock on table {} (previous holder: '{}')", tableId, currentHolder);
                tableRealtimePublisher.broadcastTableUnlocked(tenantId, branchId, tableId);
            } else {
                log.warn("[TABLE LOCK] Ignore release lock on table {}: Request by '{}' but held by '{}'",
                        tableId, lockedBy, currentHolder);
            }
        } catch (Exception ex) {
            log.error("[TABLE LOCK ERROR] Redis error releasing lock for table {}: {}", tableId, ex.getMessage());
        }
    }

    public Optional<String> getLockHolder(UUID tableId, UUID tenantId, UUID branchId) {
        if (tenantId == null || tableId == null) {
            return Optional.empty();
        }

        try {
            String key = buildLockKey(tenantId, branchId, tableId);
            return Optional.ofNullable(stringRedisTemplate.opsForValue().get(key));
        } catch (Exception ex) {
            log.debug("[TABLE LOCK] Redis read exception: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    public Optional<String> getLockHolder(UUID tableId, UUID tenantId) {
        return getLockHolder(tableId, tenantId, null);
    }
}
