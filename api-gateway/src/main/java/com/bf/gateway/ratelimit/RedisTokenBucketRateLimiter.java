package com.bf.gateway.ratelimit;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@Component
public class RedisTokenBucketRateLimiter {

    @Getter
    @Value("${gateway.rate-limit.replenish-rate:10}")
    private long replenishRate;

    @Getter
    @Value("${gateway.rate-limit.burst-capacity:20}")
    private long burstCapacity;

    private final ReactiveStringRedisTemplate redisTemplate;
    private final RedisScript<List<Long>> tokenBucketScript;
    private final Map<String, InMemoryBucket> localBuckets = new ConcurrentHashMap<>();
    private final AtomicBoolean loggedFallbackWarning = new AtomicBoolean(false);

    public RedisTokenBucketRateLimiter(ReactiveStringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;

        // Lua Script Token Bucket tiêu chuẩn tương thích Redis cluster / standalone
        String luaScript = """
            local key_tokens = KEYS[1]
            local key_timestamp = KEYS[2]
            
            local replenish_rate = tonumber(ARGV[1])
            local burst_capacity = tonumber(ARGV[2])
            local now = tonumber(ARGV[3])
            local requested = tonumber(ARGV[4])
            
            local fill_time = burst_capacity / replenish_rate
            local ttl = math.floor(fill_time * 2)
            
            local last_tokens = tonumber(redis.call('get', key_tokens))
            if last_tokens == nil then
              last_tokens = burst_capacity
            end
            
            local last_refreshed = tonumber(redis.call('get', key_timestamp))
            if last_refreshed == nil then
              last_refreshed = now
            end
            
            local delta = math.max(0, now - last_refreshed)
            local filled_tokens = math.min(burst_capacity, last_tokens + (delta * replenish_rate))
            local allowed = filled_tokens >= requested
            local new_tokens = filled_tokens
            
            if allowed then
              new_tokens = filled_tokens - requested
            end
            
            redis.call('setex', key_tokens, ttl, new_tokens)
            redis.call('setex', key_timestamp, ttl, now)
            
            return { allowed and 1 or 0, math.floor(new_tokens) }
            """;

        DefaultRedisScript<List<Long>> script = new DefaultRedisScript<>();
        script.setScriptText(luaScript);
        script.setResultType((Class<List<Long>>) (Class<?>) List.class);
        this.tokenBucketScript = script;
    }

    public Mono<RateLimitResult> isAllowed(String id) {
        String tokenKey = "request_rate_limiter.{" + id + "}.tokens";
        String timestampKey = "request_rate_limiter.{" + id + "}.timestamp";
        List<String> keys = List.of(tokenKey, timestampKey);

        long nowInSeconds = Instant.now().getEpochSecond();
        List<String> args = List.of(
                String.valueOf(replenishRate),
                String.valueOf(burstCapacity),
                String.valueOf(nowInSeconds),
                "1"
        );

        return redisTemplate.execute(tokenBucketScript, keys, args)
                .next()
                .timeout(Duration.ofMillis(500))
                .map(result -> {
                    boolean allowed = result != null && !result.isEmpty() && result.get(0) == 1L;
                    long tokensLeft = (result != null && result.size() > 1) ? result.get(1) : 0L;
                    return new RateLimitResult(allowed, tokensLeft, replenishRate, burstCapacity);
                })
                .onErrorResume(e -> {
                    if (loggedFallbackWarning.compareAndSet(false, true)) {
                        log.warn("[RATE LIMITER] Redis unavailable or timed out ({}). Activating in-memory Token Bucket fallback for resilience.", e.getMessage());
                    }
                    return Mono.just(checkInMemory(id));
                });
    }

    private RateLimitResult checkInMemory(String id) {
        InMemoryBucket bucket = localBuckets.computeIfAbsent(id, k -> new InMemoryBucket(burstCapacity, System.currentTimeMillis()));
        synchronized (bucket) {
            long now = System.currentTimeMillis();
            double secondsPassed = Math.max(0, (now - bucket.lastRefreshedMs) / 1000.0);
            bucket.tokens = Math.min(burstCapacity, bucket.tokens + (secondsPassed * replenishRate));
            bucket.lastRefreshedMs = now;

            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0;
                return new RateLimitResult(true, (long) bucket.tokens, replenishRate, burstCapacity);
            } else {
                return new RateLimitResult(false, 0L, replenishRate, burstCapacity);
            }
        }
    }

    public void setReplenishRate(long replenishRate) {
        this.replenishRate = replenishRate;
    }

    public void setBurstCapacity(long burstCapacity) {
        this.burstCapacity = burstCapacity;
    }

    private static class InMemoryBucket {
        double tokens;
        long lastRefreshedMs;

        InMemoryBucket(double tokens, long lastRefreshedMs) {
            this.tokens = tokens;
            this.lastRefreshedMs = lastRefreshedMs;
        }
    }

    public record RateLimitResult(boolean isAllowed, long tokensRemaining, long replenishRate, long burstCapacity) {}
}

