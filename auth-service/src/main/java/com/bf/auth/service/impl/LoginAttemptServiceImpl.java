package com.bf.auth.service.impl;

import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.LoginAttemptService;

import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Triển khai dịch vụ theo dõi số lần đăng nhập sai và khóa tạm thời tài khoản. Redis is
 * authoritative when configured. A Redis failure never becomes a fresh local attempt budget.
 */
@Slf4j
@Service
public class LoginAttemptServiceImpl implements LoginAttemptService {

    public static final String ATTEMPTS_PREFIX = "auth:login:attempts:";
    public static final String LOCKOUT_PREFIX = "auth:login:lockout:";

    private static final DefaultRedisScript<Long> RECORD_FAILURE =
            new DefaultRedisScript<>(
                    """
                    if redis.call('EXISTS', KEYS[2]) == 1 then return -1 end
                    local attempts = redis.call('INCR', KEYS[1])
                    if attempts == 1 then redis.call('EXPIRE', KEYS[1], ARGV[2]) end
                    if attempts >= tonumber(ARGV[1]) then
                        redis.call('SET', KEYS[2], '1', 'EX', ARGV[2])
                        redis.call('DEL', KEYS[1])
                    end
                    return attempts
                    """,
                    Long.class);

    @Value("${security.auth.max-failed-attempts:5}")
    private int maxFailedAttempts;

    @Value("${security.auth.lockout-duration-minutes:15}")
    private int lockoutDurationMinutes;

    @Autowired(required = false)
    private StringRedisTemplate redisTemplate;

    // Fallback in-memory maps khi Redis không sẵn sàng hoặc trong môi trường Unit Test
    private final Map<String, Integer> localAttempts = new ConcurrentHashMap<>();
    private final Map<String, Long> localLockouts = new ConcurrentHashMap<>();
    private final Map<String, Long> localAttemptExpiries = new ConcurrentHashMap<>();

    @Override
    public void recordLoginFailure(String email) {
        if (email == null || email.isBlank()) {
            return;
        }
        String normalizedEmail = email.toLowerCase(Locale.ROOT).trim();

        if (isBlocked(normalizedEmail)) {
            log.warn(
                    "Account '{}' is already temporarily locked. Skipping failure recording.",
                    normalizedEmail);
            return;
        }

        if (redisTemplate != null) {
            try {
                Long attempts =
                        redisTemplate.execute(
                                RECORD_FAILURE,
                                List.of(
                                        ATTEMPTS_PREFIX + normalizedEmail,
                                        LOCKOUT_PREFIX + normalizedEmail),
                                Integer.toString(maxFailedAttempts),
                                Long.toString(lockoutDurationMinutes * 60L));
                if (attempts == null) {
                    throw new RevocationOperationException(503);
                }
                return;
            } catch (Exception e) {
                throw new RevocationOperationException(503);
            }
        }

        // Fallback in-memory
        long now = System.currentTimeMillis();
        Long attemptExpiry = localAttemptExpiries.get(normalizedEmail);
        if (attemptExpiry != null && now > attemptExpiry) {
            localAttempts.remove(normalizedEmail);
            localAttemptExpiries.remove(normalizedEmail);
        }

        int attempts = localAttempts.merge(normalizedEmail, 1, Integer::sum);
        localAttemptExpiries.putIfAbsent(
                normalizedEmail, now + (lockoutDurationMinutes * 60 * 1000L));

        log.info(
                "[FALLBACK] Failed login attempt recorded for '{}'. Total attempts: {}/{}",
                normalizedEmail,
                attempts,
                maxFailedAttempts);

        if (attempts >= maxFailedAttempts) {
            long lockoutExpiry = now + (lockoutDurationMinutes * 60 * 1000L);
            localLockouts.put(normalizedEmail, lockoutExpiry);
            localAttempts.remove(normalizedEmail);
            localAttemptExpiries.remove(normalizedEmail);
            log.warn(
                    "[FALLBACK] Account '{}' has been TEMPORARILY LOCKED for {} minutes due to {}"
                            + " failed attempts",
                    normalizedEmail,
                    lockoutDurationMinutes,
                    attempts);
        }
    }

    @Override
    public void recordLoginSuccess(String email) {
        if (email == null || email.isBlank()) {
            return;
        }
        String normalizedEmail = email.toLowerCase(Locale.ROOT).trim();

        if (redisTemplate != null) {
            try {
                redisTemplate.delete(ATTEMPTS_PREFIX + normalizedEmail);
                redisTemplate.delete(LOCKOUT_PREFIX + normalizedEmail);
                log.debug("Cleared login attempts and lockout for '{}' in Redis", normalizedEmail);
            } catch (Exception e) {
                throw new RevocationOperationException(503);
            }
        }

        localAttempts.remove(normalizedEmail);
        localLockouts.remove(normalizedEmail);
        localAttemptExpiries.remove(normalizedEmail);
        log.debug("Cleared local in-memory login attempts for '{}'", normalizedEmail);
    }

    @Override
    public boolean isBlocked(String email) {
        if (email == null || email.isBlank()) {
            return false;
        }
        String normalizedEmail = email.toLowerCase(Locale.ROOT).trim();

        if (redisTemplate != null) {
            try {
                Boolean hasKey = redisTemplate.hasKey(LOCKOUT_PREFIX + normalizedEmail);
                if (Boolean.TRUE.equals(hasKey)) {
                    return true;
                }
            } catch (Exception e) {
                throw new RevocationOperationException(503);
            }
        }

        Long expiry = localLockouts.get(normalizedEmail);
        if (expiry != null) {
            if (System.currentTimeMillis() < expiry) {
                return true;
            } else {
                localLockouts.remove(normalizedEmail);
            }
        }
        return false;
    }

    @Override
    public long getRemainingLockoutSeconds(String email) {
        if (email == null || email.isBlank()) {
            return 0L;
        }
        String normalizedEmail = email.toLowerCase(Locale.ROOT).trim();

        if (redisTemplate != null) {
            try {
                Long ttl = redisTemplate.getExpire(LOCKOUT_PREFIX + normalizedEmail);
                if (ttl != null && ttl > 0) {
                    return ttl;
                }
            } catch (Exception e) {
                throw new RevocationOperationException(503);
            }
        }

        Long expiry = localLockouts.get(normalizedEmail);
        if (expiry != null && expiry > System.currentTimeMillis()) {
            return (expiry - System.currentTimeMillis()) / 1000;
        }
        return 0L;
    }

    @Override
    public int getFailedAttempts(String email) {
        if (email == null || email.isBlank()) {
            return 0;
        }
        String normalizedEmail = email.toLowerCase(Locale.ROOT).trim();

        if (redisTemplate != null) {
            try {
                String val = redisTemplate.opsForValue().get(ATTEMPTS_PREFIX + normalizedEmail);
                if (val != null) {
                    return Integer.parseInt(val);
                }
            } catch (Exception e) {
                throw new RevocationOperationException(503);
            }
        }

        Long attemptExpiry = localAttemptExpiries.get(normalizedEmail);
        if (attemptExpiry != null && System.currentTimeMillis() > attemptExpiry) {
            localAttempts.remove(normalizedEmail);
            localAttemptExpiries.remove(normalizedEmail);
            return 0;
        }

        return localAttempts.getOrDefault(normalizedEmail, 0);
    }
}
