package com.bf.auth.service.impl;

import com.bf.auth.service.LoginAttemptService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Triển khai dịch vụ theo dõi số lần đăng nhập sai và khóa tạm thời tài khoản.
 * Sử dụng Redis làm bộ nhớ tập trung, có cơ chế Fallback sang In-memory khi Redis chưa sẵn sàng.
 */
@Slf4j
@Service
public class LoginAttemptServiceImpl implements LoginAttemptService {

    public static final String ATTEMPTS_PREFIX = "auth:login:attempts:";
    public static final String LOCKOUT_PREFIX = "auth:login:lockout:";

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
        String normalizedEmail = email.toLowerCase().trim();

        if (isBlocked(normalizedEmail)) {
            log.warn("Account '{}' is already temporarily locked. Skipping failure recording.", normalizedEmail);
            return;
        }

        if (redisTemplate != null) {
            try {
                String attemptsKey = ATTEMPTS_PREFIX + normalizedEmail;
                Long attempts = redisTemplate.opsForValue().increment(attemptsKey);
                if (attempts != null && attempts == 1) {
                    redisTemplate.expire(attemptsKey, Duration.ofMinutes(lockoutDurationMinutes));
                }

                log.info("Failed login attempt recorded for '{}'. Total attempts: {}/{}",
                        normalizedEmail, attempts, maxFailedAttempts);

                if (attempts != null && attempts >= maxFailedAttempts) {
                    String lockoutKey = LOCKOUT_PREFIX + normalizedEmail;
                    long lockoutSeconds = lockoutDurationMinutes * 60L;
                    long lockoutExpiryEpoch = System.currentTimeMillis() + (lockoutSeconds * 1000);
                    redisTemplate.opsForValue().set(lockoutKey, String.valueOf(lockoutExpiryEpoch), Duration.ofSeconds(lockoutSeconds));
                    redisTemplate.delete(attemptsKey);
                    log.warn("Account '{}' has been TEMPORARILY LOCKED for {} minutes due to {} failed attempts",
                            normalizedEmail, lockoutDurationMinutes, attempts);
                }
                return;
            } catch (Exception e) {
                log.warn("Redis error recording login failure for '{}': {}. Falling back to in-memory.", normalizedEmail, e.getMessage());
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
        localAttemptExpiries.putIfAbsent(normalizedEmail, now + (lockoutDurationMinutes * 60 * 1000L));

        log.info("[FALLBACK] Failed login attempt recorded for '{}'. Total attempts: {}/{}",
                normalizedEmail, attempts, maxFailedAttempts);

        if (attempts >= maxFailedAttempts) {
            long lockoutExpiry = now + (lockoutDurationMinutes * 60 * 1000L);
            localLockouts.put(normalizedEmail, lockoutExpiry);
            localAttempts.remove(normalizedEmail);
            localAttemptExpiries.remove(normalizedEmail);
            log.warn("[FALLBACK] Account '{}' has been TEMPORARILY LOCKED for {} minutes due to {} failed attempts",
                    normalizedEmail, lockoutDurationMinutes, attempts);
        }
    }

    @Override
    public void recordLoginSuccess(String email) {
        if (email == null || email.isBlank()) {
            return;
        }
        String normalizedEmail = email.toLowerCase().trim();

        if (redisTemplate != null) {
            try {
                redisTemplate.delete(ATTEMPTS_PREFIX + normalizedEmail);
                redisTemplate.delete(LOCKOUT_PREFIX + normalizedEmail);
                log.debug("Cleared login attempts and lockout for '{}' in Redis", normalizedEmail);
            } catch (Exception e) {
                log.warn("Redis error clearing login attempts for '{}': {}", normalizedEmail, e.getMessage());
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
        String normalizedEmail = email.toLowerCase().trim();

        if (redisTemplate != null) {
            try {
                Boolean hasKey = redisTemplate.hasKey(LOCKOUT_PREFIX + normalizedEmail);
                if (Boolean.TRUE.equals(hasKey)) {
                    return true;
                }
            } catch (Exception e) {
                log.warn("Redis error checking lockout for '{}': {}. Falling back to in-memory.", normalizedEmail, e.getMessage());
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
        String normalizedEmail = email.toLowerCase().trim();

        if (redisTemplate != null) {
            try {
                Long ttl = redisTemplate.getExpire(LOCKOUT_PREFIX + normalizedEmail);
                if (ttl != null && ttl > 0) {
                    return ttl;
                }
            } catch (Exception e) {
                log.warn("Redis error fetching remaining lockout TTL for '{}': {}", normalizedEmail, e.getMessage());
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
        String normalizedEmail = email.toLowerCase().trim();

        if (redisTemplate != null) {
            try {
                String val = redisTemplate.opsForValue().get(ATTEMPTS_PREFIX + normalizedEmail);
                if (val != null) {
                    return Integer.parseInt(val);
                }
            } catch (Exception e) {
                log.warn("Redis error fetching failed attempts for '{}': {}", normalizedEmail, e.getMessage());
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
