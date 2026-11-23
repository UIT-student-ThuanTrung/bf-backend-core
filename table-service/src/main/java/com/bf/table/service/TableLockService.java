package com.bf.table.service;

import com.bf.table.dto.response.TableLockResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class TableLockService {
    // One user owns a key. These are not per-device or per-acquisition fencing tokens.
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ACQUIRE = new DefaultRedisScript<>("""
            local holder = redis.call('GET', KEYS[1])
            if not holder then
                redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2], 'NX')
                return {1, ARGV[1]}
            elseif holder == ARGV[1] then
                redis.call('PEXPIRE', KEYS[1], ARGV[2])
                return {2, holder}
            end
            return {0, holder}
            """, List.class);
    private static final RedisScript<Long> RELEASE = new DefaultRedisScript<>("""
            local holder = redis.call('GET', KEYS[1])
            if not holder then return 0 end
            if holder == ARGV[1] then return redis.call('DEL', KEYS[1]) end
            return -1
            """, Long.class);

    private final StringRedisTemplate stringRedisTemplate;
    private final TableRealtimePublisher tableRealtimePublisher;
    @Value("${table.lock.ttl-seconds:60}") private long ttlSeconds;

    /** The operation may have committed before its response was lost. Never imply rollback. */
    public static class LockStoreUnavailableException extends RuntimeException {
        public LockStoreUnavailableException() {
            super("Table lock outcome unknown; Redis may have applied the operation. Verify state or retry safely.");
        }
    }

    private String buildLockKey(UUID tenantId, UUID branchId, UUID tableId) {
        return "table:lock:" + tenantId + ":" + branchId + ":" + tableId;
    }

    private void validate(UUID table, String owner, UUID tenant, UUID branch) {
        if (table == null || tenant == null || branch == null || owner == null || owner.isBlank()) {
            throw new IllegalArgumentException("Verified lock owner and scope required");
        }
        if (!UUID.fromString(owner).toString().equals(owner) || ttlSeconds <= 0) {
            throw new IllegalArgumentException("Canonical user UUID and positive lock TTL required");
        }
    }

    public TableLockResponse acquireLock(UUID tableId, String lockedBy, UUID tenantId, UUID branchId) {
        validate(tableId, lockedBy, tenantId, branchId);
        long milliseconds = Math.multiplyExact(ttlSeconds, 1000L);
        List<?> result;
        try {
            result = stringRedisTemplate.execute(ACQUIRE, List.of(buildLockKey(tenantId, branchId, tableId)),
                    lockedBy, Long.toString(milliseconds));
        } catch (RuntimeException failure) {
            log.warn("[TABLE LOCK] Acquire/renew outcome unknown for table {} ({})", tableId, failure.getClass().getSimpleName());
            throw new LockStoreUnavailableException();
        }
        if (result == null || result.size() != 2 || !(result.getFirst() instanceof Number status)
                || !(result.get(1) instanceof String holder)) { throw new LockStoreUnavailableException(); }
        long code = status.longValue();
        if (code == 0) {
            return new TableLockResponse(tableId, false, holder, 0L, "Table is currently locked by: " + holder);
        }
        if ((code != 1 && code != 2) || !lockedBy.equals(holder)) { throw new LockStoreUnavailableException(); }
        if (code == 1) {
            try { tableRealtimePublisher.broadcastTableLocked(tenantId, branchId, tableId, lockedBy); }
            catch (RuntimeException publicationFailure) {
                log.warn("[TABLE LOCK] Redis acquisition confirmed; realtime publication failed for table {}", tableId);
            }
        }
        return new TableLockResponse(tableId, true, lockedBy, ttlSeconds,
                code == 1 ? "Table locked successfully" : "Table lock extended successfully");
    }

    public void releaseLock(UUID tableId, String lockedBy, UUID tenantId, UUID branchId) {
        validate(tableId, lockedBy, tenantId, branchId);
        Long result;
        try {
            result = stringRedisTemplate.execute(RELEASE, List.of(buildLockKey(tenantId, branchId, tableId)), lockedBy);
        } catch (RuntimeException failure) {
            log.warn("[TABLE LOCK] Release outcome unknown for table {} ({})", tableId, failure.getClass().getSimpleName());
            throw new LockStoreUnavailableException();
        }
        if (result == null || result < -1 || result > 1) { throw new LockStoreUnavailableException(); }
        if (result == -1) { throw new AccessDeniedException("Only the verified holder can release this lock"); }
        if (result == 1) {
            try { tableRealtimePublisher.broadcastTableUnlocked(tenantId, branchId, tableId); }
            catch (RuntimeException publicationFailure) {
                log.warn("[TABLE LOCK] Redis release confirmed; realtime publication failed for table {}", tableId);
            }
        }
    }

    public Optional<String> getLockHolder(UUID tableId, UUID tenantId, UUID branchId) {
        if (tenantId == null || branchId == null || tableId == null) { return Optional.empty(); }
        try {
            return Optional.ofNullable(stringRedisTemplate.opsForValue().get(buildLockKey(tenantId, branchId, tableId)));
        } catch (Exception failure) {
            // Existing read-model fallback retained; it is not authoritative outage reconciliation.
            log.debug("[TABLE LOCK] Read model unavailable for table {}", tableId);
            return Optional.empty();
        }
    }
}
