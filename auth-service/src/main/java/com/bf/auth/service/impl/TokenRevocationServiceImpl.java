package com.bf.auth.service.impl;

import com.bf.auth.service.TokenRevocationService;
import com.nimbusds.jwt.SignedJWT;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Triển khai dịch vụ thu hồi token sử dụng Redis Blacklist với cơ chế In-memory fallback.
 */
@Slf4j
@Service
public class TokenRevocationServiceImpl implements TokenRevocationService {

    public static final String BLACKLIST_PREFIX = "blacklist:token:";
    public static final String USER_REVOCATION_PREFIX = "blacklist:user:";
    public static final String TENANT_REVOCATION_PREFIX = "blacklist:tenant:";

    @Autowired(required = false)
    private StringRedisTemplate redisTemplate;

    // Fallback in-memory map khi Redis chưa sẵn sàng hoặc cho môi trường unit test
    private final Map<String, Long> localBlacklist = new ConcurrentHashMap<>();
    private final Map<UUID, Long> localUserRevocations = new ConcurrentHashMap<>();
    private final Map<UUID, Long> localTenantRevocations = new ConcurrentHashMap<>();

    @Override
    public void revokeToken(String token) {
        try {
            SignedJWT signedJWT = SignedJWT.parse(token);
            String jti = signedJWT.getJWTClaimsSet().getJWTID();
            Date exp = signedJWT.getJWTClaimsSet().getExpirationTime();

            if (jti == null || jti.isBlank()) {
                log.warn("Cannot revoke token: missing 'jti' claim");
                return;
            }

            long ttlSeconds = 3600; // Mặc định 1 giờ nếu không có exp
            if (exp != null) {
                ttlSeconds = Math.max(0, (exp.getTime() - System.currentTimeMillis()) / 1000);
            }

            if (ttlSeconds <= 0) {
                log.debug("Token with jti '{}' is already expired. No need to blacklist.", jti);
                return;
            }

            String key = BLACKLIST_PREFIX + jti;
            if (redisTemplate != null) {
                redisTemplate.opsForValue().set(key, "revoked", Duration.ofSeconds(ttlSeconds));
                log.info("Token with jti '{}' successfully added to Redis blacklist (TTL: {}s)", jti, ttlSeconds);
            } else {
                localBlacklist.put(jti, System.currentTimeMillis() + ttlSeconds * 1000);
                log.info("Token with jti '{}' added to local in-memory blacklist (TTL: {}s)", jti, ttlSeconds);
            }
        } catch (Exception e) {
            log.error("Failed to parse and revoke token: {}", e.getMessage(), e);
        }
    }

    @Override
    public boolean isTokenRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }

        if (redisTemplate != null) {
            try {
                return Boolean.TRUE.equals(redisTemplate.hasKey(BLACKLIST_PREFIX + jti));
            } catch (Exception e) {
                log.warn("Redis error checking token revocation: {}", e.getMessage());
            }
        }

        Long expiry = localBlacklist.get(jti);
        if (expiry != null) {
            if (System.currentTimeMillis() < expiry) {
                return true;
            } else {
                localBlacklist.remove(jti);
            }
        }
        return false;
    }

    @Override
    public void revokeAllUserTokens(UUID userId) {
        if (userId == null) {
            return;
        }
        long nowEpochSeconds = Instant.now().getEpochSecond();
        long ttlSeconds = 28800; // 8 giờ (khớp thời hạn tối đa của JWT)
        String key = USER_REVOCATION_PREFIX + userId + ":revoked_at";

        if (redisTemplate != null) {
            try {
                redisTemplate.opsForValue().set(key, String.valueOf(nowEpochSeconds), Duration.ofSeconds(ttlSeconds));
                log.info("All tokens for user '{}' revoked at epoch {}s (TTL: {}s) in Redis", userId, nowEpochSeconds, ttlSeconds);
            } catch (Exception e) {
                log.warn("Redis error setting user revocation for '{}': {}. Falling back to in-memory.", userId, e.getMessage());
            }
        }

        localUserRevocations.put(userId, nowEpochSeconds);
        log.info("All tokens for user '{}' revoked at epoch {}s in local fallback map", userId, nowEpochSeconds);
    }

    @Override
    public boolean isUserTokenRevoked(UUID userId, long iatEpochSeconds) {
        if (userId == null) {
            return false;
        }

        if (redisTemplate != null) {
            try {
                String val = redisTemplate.opsForValue().get(USER_REVOCATION_PREFIX + userId + ":revoked_at");
                if (val != null) {
                    long revokedAt = Long.parseLong(val);
                    return iatEpochSeconds <= revokedAt;
                }
            } catch (Exception e) {
                log.warn("Redis error checking user revocation for '{}': {}", userId, e.getMessage());
            }
        }

        Long localRevokedAt = localUserRevocations.get(userId);
        if (localRevokedAt != null) {
            return iatEpochSeconds <= localRevokedAt;
        }
        return false;
    }

    @Override
    public void revokeTenant(UUID tenantId) {
        if (tenantId == null) {
            return;
        }
        long nowEpochSeconds = Instant.now().getEpochSecond();
        long ttlSeconds = 86400; // 24 giờ
        String key = TENANT_REVOCATION_PREFIX + tenantId + ":revoked_at";

        if (redisTemplate != null) {
            try {
                redisTemplate.opsForValue().set(key, String.valueOf(nowEpochSeconds), Duration.ofSeconds(ttlSeconds));
                log.info("Tenant '{}' revoked at epoch {}s (TTL: {}s) in Redis", tenantId, nowEpochSeconds, ttlSeconds);
            } catch (Exception e) {
                log.warn("Redis error setting tenant revocation for '{}': {}. Falling back to in-memory.", tenantId, e.getMessage());
            }
        }

        localTenantRevocations.put(tenantId, nowEpochSeconds);
        log.info("Tenant '{}' revoked at epoch {}s in local fallback map", tenantId, nowEpochSeconds);
    }

    @Override
    public void unrevokeTenant(UUID tenantId) {
        if (tenantId == null) {
            return;
        }
        String key = TENANT_REVOCATION_PREFIX + tenantId + ":revoked_at";
        if (redisTemplate != null) {
            try {
                redisTemplate.delete(key);
                log.info("Tenant '{}' unrevoked in Redis", tenantId);
            } catch (Exception e) {
                log.warn("Redis error deleting tenant revocation for '{}': {}", tenantId, e.getMessage());
            }
        }

        localTenantRevocations.remove(tenantId);
        log.info("Tenant '{}' unrevoked in local fallback map", tenantId);
    }

    @Override
    public boolean isTenantRevoked(UUID tenantId, long iatEpochSeconds) {
        if (tenantId == null) {
            return false;
        }

        if (redisTemplate != null) {
            try {
                String val = redisTemplate.opsForValue().get(TENANT_REVOCATION_PREFIX + tenantId + ":revoked_at");
                if (val != null) {
                    long revokedAt = Long.parseLong(val);
                    return iatEpochSeconds <= revokedAt;
                }
            } catch (Exception e) {
                log.warn("Redis error checking tenant revocation for '{}': {}", tenantId, e.getMessage());
            }
        }

        Long localRevokedAt = localTenantRevocations.get(tenantId);
        if (localRevokedAt != null) {
            return iatEpochSeconds <= localRevokedAt;
        }
        return false;
    }
}
