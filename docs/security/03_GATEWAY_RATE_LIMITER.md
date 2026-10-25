# Chi Tiết Mã Nguồn: `RedisTokenBucketRateLimiter.java` & `RateLimitingGlobalFilter.java`

> **Đường dẫn tệp:**
> * [`api-gateway/src/main/java/com/bf/gateway/ratelimit/RedisTokenBucketRateLimiter.java`](file:///d:/bf-backend-core/api-gateway/src/main/java/com/bf/gateway/ratelimit/RedisTokenBucketRateLimiter.java)
> * [`api-gateway/src/main/java/com/bf/gateway/filter/RateLimitingGlobalFilter.java`](file:///d:/bf-backend-core/api-gateway/src/main/java/com/bf/gateway/filter/RateLimitingGlobalFilter.java)  
> **Module:** `api-gateway`  
> **Thành phần:** Rate Limiter & Security Global Filter  
> **Vai trò:** Bảo vệ hệ thống khỏi tấn công từ chối dịch vụ (DoS/DDoS), chống brute-force quét mã PIN/password bằng thuật toán **Token Bucket** chạy trên Redis, kèm cơ chế tự phục hồi (Self-Healing Fallback) sang bộ nhớ cục bộ (In-Memory) khi Redis gặp sự cố.

---

## PHẦN A: `RedisTokenBucketRateLimiter.java`

### 1. Khai Báo Lớp, Thuộc Tính & Constructor (Lines 19 – 81)

```java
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
```

#### Giải thích chi tiết:
* `@Value("${gateway.rate-limit.replenish-rate:10}")`: Tốc độ hồi phục token mỗi giây (mặc định: 10 token/giây).
* `@Value("${gateway.rate-limit.burst-capacity:20}")`: Dung lượng tối đa của bucket (cho phép bùng nổ tức thời tối đa 20 request).
* `ReactiveStringRedisTemplate redisTemplate`: Bộ thao tác Redis phi đồng bộ, Non-blocking trong Netty event loop.
* `RedisScript<List<Long>> tokenBucketScript`: Kịch bản Lua nguyên tử (Atomic Lua Script) thực thi trực tiếp trên Redis server.
* `Map<String, InMemoryBucket> localBuckets`: Bảng băm đồng thời (`ConcurrentHashMap`) dùng để lưu trữ bucket cục bộ trong RAM của Gateway khi Redis mất kết nối.
* `AtomicBoolean loggedFallbackWarning`: Cờ nguyên tử đảm bảo chỉ in 1 dòng log cảnh báo khi kích hoạt chế độ Fallback, tránh làm tràn file log khi có sự cố.

#### Đoạn Lua Script trong Constructor (Lines 40 – 75):
```lua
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
```
* **Tại sao phải dùng Lua Script?** Trong môi trường phân tán nhiều luồng, việc đọc token hiện tại, tính toán hồi phục và trừ token nếu làm bằng nhiều lệnh Redis riêng lẻ sẽ bị lỗi Race Condition. Lua Script được Redis thực thi dưới dạng **một giao dịch nguyên tử (Atomic)** duy nhất, loại bỏ hoàn toàn khả năng 2 request đồng thời cùng trừ token.
* `delta = math.max(0, now - last_refreshed)`: Tính khoảng thời gian đã trôi qua kể từ lần request trước.
* `filled_tokens = math.min(burst_capacity, last_tokens + (delta * replenish_rate))`: Hồi phục token theo thời gian trôi qua, nhưng không vượt quá sức chứa tối đa (`burst_capacity`).
* `redis.call('setex', key_tokens, ttl, new_tokens)`: Lưu lại số token còn lại kèm thời gian hết hạn TTL (Time-To-Live). Nếu IP đó không gửi request nữa, Redis tự giải phóng RAM.
* Trả về mảng 2 phần tử: `{ 1 nếu được phép (hoặc 0 nếu bị chặn), số token còn lại }`.

---

### 2. Hàm `isAllowed(String id)` (Lines 83 – 110)

> **Mục đích:** Kiểm tra xem một định danh (IP hoặc User ID) có được phép thực hiện request tiếp theo hay không.

```java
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
```

#### Giải thích từng dòng code:
1. `String tokenKey = "request_rate_limiter.{" + id + "}.tokens";`: Tạo khóa Redis lưu số lượng token. Cặp ngoặc nhọn `{id}` đảm bảo tuân thủ cơ chế **Hash Tag** của Redis Cluster, giúp cả 2 key `tokens` và `timestamp` luôn nằm trên cùng một Hash Slot.
2. `long nowInSeconds = Instant.now().getEpochSecond();`: Lấy mốc thời gian hiện tại theo giây Unix Epoch.
3. `redisTemplate.execute(tokenBucketScript, keys, args)`: Gửi script và tham số xuống Redis server.
4. `.timeout(Duration.ofMillis(500))`: Thiết lập thời gian chờ tối đa 500ms. Nếu Redis bị nghẽn mạng quá nửa giây, Gateway lập tức hủy chờ để tránh làm treo request của người dùng.
5. `.map(result -> { ... })`: Đọc kết quả từ Lua Script và đóng gói vào đối tượng `RateLimitResult`.
6. `.onErrorResume(e -> { ... })`: **Cơ chế tự phục hồi (Self-Healing)**: Nếu Redis sập hoặc quá tải mạng, Gateway không bao giờ quăng lỗi 500 cho khách hàng, mà tự động chuyển sang gọi `checkInMemory(id)`.

---

### 3. Hàm `checkInMemory(String id)` (Lines 112 – 127)

> **Mục đích:** Thuật toán Token Bucket chạy trên RAM cục bộ của máy chủ Gateway khi Redis mất kết nối.

```java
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
```

#### Giải thích từng dòng code:
1. `localBuckets.computeIfAbsent(...)`: Lấy bucket của IP từ `ConcurrentHashMap`, nếu chưa có thì khởi tạo mới với đầy đủ `burstCapacity`.
2. `synchronized (bucket)`: Khóa luồng trên từng bucket cụ thể để đảm bảo an toàn đa luồng (Thread-safe) mà không làm nghẽn các IP khác.
3. `double secondsPassed = Math.max(0, (now - bucket.lastRefreshedMs) / 1000.0);`: Tính số giây đã trôi qua chính xác đến mili-giây.
4. `bucket.tokens = Math.min(burstCapacity, bucket.tokens + (secondsPassed * replenishRate));`: Cộng thêm số token được sinh ra trong khoảng thời gian trôi qua.
5. `if (bucket.tokens >= 1.0)`: Nếu còn đủ ít nhất 1 token $\rightarrow$ trừ 1 token và cho phép request đi qua (`true`). Nếu hết token $\rightarrow$ từ chối (`false`).

---

## PHẦN B: `RateLimitingGlobalFilter.java`

> **Mục đích:** Nhúng logic giới hạn lưu lượng vào chuỗi Global Filter của Gateway, kiểm tra địa chỉ IP của Client và trả về mã lỗi **HTTP 429 Too Many Requests** khi vi phạm.

### Hàm `filter(ServerWebExchange exchange, GatewayFilterChain chain)` (Lines 38 – 67)

```java
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();

        if (!path.startsWith("/api/")) {
            return chain.filter(exchange);
        }

        return ipKeyResolver.resolve(exchange)
                .defaultIfEmpty("127.0.0.1")
                .flatMap(key -> rateLimiter.isAllowed(key)
                        .flatMap(result -> {
                            ServerHttpResponse response = exchange.getResponse();

                            response.getHeaders().set(HEADER_REPLENISH_RATE, String.valueOf(result.replenishRate()));
                            response.getHeaders().set(HEADER_BURST_CAPACITY, String.valueOf(result.burstCapacity()));
                            response.getHeaders().set(HEADER_REMAINING, String.valueOf(result.tokensRemaining()));

                            if (result.isAllowed()) {
                                return chain.filter(exchange);
                            }

                            log.warn("[RATE LIMIT BLOCKED] Key: {} exceeded rate limit on path: {}", key, path);
                            response.getHeaders().set(HEADER_RETRY_AFTER, "1");
                            return writeRateLimitExceededResponse(exchange, path);
                        }));
    }
```

#### Giải thích từng dòng code:
1. `if (!path.startsWith("/api/"))`: Bỏ qua các file tĩnh hoặc Swagger UI, chỉ áp dụng Rate Limit cho các endpoint API nghiệp vụ.
2. `ipKeyResolver.resolve(exchange)`: Phân giải địa chỉ IP thật của Client (hỗ trợ đọc qua header `X-Forwarded-For` khi đứng sau Load Balancer/Cloudflare).
3. `response.getHeaders().set(...)`: Đính kèm các HTTP Header tiêu chuẩn RFC về Rate Limit:
   * `X-RateLimit-Replenish-Rate`: Tốc độ hồi phục.
   * `X-RateLimit-Burst-Capacity`: Sức chứa tối đa.
   * `X-RateLimit-Remaining`: Số lượng token còn lại.
4. `if (result.isAllowed())`: Nếu còn token, tiếp tục chuyển tiếp request cho filter tiếp theo (`chain.filter`).
5. `response.getHeaders().set(HEADER_RETRY_AFTER, "1");`: Báo cho client biết cần chờ 1 giây trước khi thử gửi lại.
6. `writeRateLimitExceededResponse(...)`: Đóng gói JSON trả về mã lỗi **429 Too Many Requests**.

### Hàm `getOrder()` (Lines 93 – 95)
* Trả về `Ordered.HIGHEST_PRECEDENCE + 3`.
* Chạy ngay sau khi tạo `X-Request-Id` và trước `JwtAuthGlobalFilter`. Nếu một kẻ tấn công đang gửi hàng triệu request rác, Gateway sẽ chặn ngay ở tầng Rate Limit mà không cần tốn tài nguyên giải mã JWT.
