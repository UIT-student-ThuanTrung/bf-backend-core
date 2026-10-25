package com.bf.auth.service.impl;

import com.bf.auth.service.TokenRevocationService;
import com.nimbusds.jwt.SignedJWT;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Triển khai dịch vụ thu hồi token sử dụng Redis Blacklist với cơ chế In-memory fallback.
 */
@Slf4j
@Service
public class TokenRevocationServiceImpl implements TokenRevocationService {

    public static final String BLACKLIST_PREFIX = "blacklist:token:";

    @Autowired(required = false)
    private StringRedisTemplate redisTemplate;

    // Fallback in-memory map khi Redis chưa sẵn sàng hoặc cho môi trường unit test
    private final Map<String, Long> localBlacklist = new ConcurrentHashMap<>();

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
}
