# 🛡️ API Gateway, Bảo Mật Đa Tầng & Cơ Chế Rate Limiting (Resilience)

## 1. Vai Trò Của Central API Gateway

**`api-gateway`** (chạy tại cổng `8080`) là lớp biên tiếp nhận đầu tiên của toàn bộ hệ sinh thái `bf-backend-core`. 

Gateway chịu trách nhiệm:
1. **Định tuyến yêu cầu (Dynamic Routing):** Chuyển tiếp các request từ client đến đúng microservice đích dựa trên tiền tố đường dẫn và cấu hình biến môi trường linh hoạt.
2. **Gom tài liệu Swagger UI tập trung:** Tổng hợp API Docs của toàn bộ các service con vào một trang hiển thị duy nhất.
3. **Bảo vệ hệ thống đa tầng (Multi-layer Security Filters):** Lọc request rác, chặn tấn công Path Traversal, chặn header độc hại trước khi request chạm tới các service nghiệp vụ phía sau.
4. **Phòng chống quá tải (Token Bucket Rate Limiting):** Kiểm soát lưu lượng truy cập bằng thuật toán Token Bucket với Redis phân tán và cơ chế tự phục hồi In-Memory.

---

## 2. Đường Đi Của Yêu Cầu Qua Pipeline Bộ Lọc (Request Pipeline Flow)

Mọi HTTP Request gửi tới API Gateway đều đi qua chuỗi bộ lọc toàn cục (Global Filters) theo thứ tự ưu tiên:

```mermaid
flowchart TD
    Req["Incoming HTTP Request"] --> F1["1. CorrelationIdGlobalFilter\n(Order: HIGHEST_PRECEDENCE)"]
    
    F1 -->|Gán X-Request-Id & Start Timer| F2["2. RequestValidationGlobalFilter\n(Order: HIGHEST_PRECEDENCE + 1)"]
    
    subgraph Sanitization["Kiểm Tra Tính Hợp Lệ Request"]
        F2 --> V1{"Path có chứa '..' hoặc '//'?"}
        V1 -- Có --> E400["HTTP 400 Bad Request\n(Chặn Path Traversal)"]
        V1 -- Không --> V2{"Payload > 10MB?"}
        V2 -- Có --> E413["HTTP 413 Payload Too Large"]
        V2 -- Không --> V3{"Client bị blacklist?"}
        V3 -- Có --> E403["HTTP 403 Forbidden"]
        V3 -- Không --> Pass["Hợp lệ"]
    end
    
    Pass --> F3["3. RateLimitingGlobalFilter\n(Order: HIGHEST_PRECEDENCE + 2)"]
    
    subgraph RateLimiting["Kiểm Soát Tần Suất (Rate Limiting)"]
        F3 --> RL{"Redis Token Bucket\n(Replenish: 10/s, Burst: 20)"}
        RL -- Vượt ngưỡng --> E429["HTTP 429 Too Many Requests\n(Kèm Retry-After header)"]
        RL -- Redis Lỗi/Timeout --> LocalBucket["Zero-Downtime Fallback:\nIn-Memory Token Bucket"]
        RL -- Hợp lệ --> Downstream["Định tuyến xuống Microservice đích\n(auth-service, catalog-service, recipe-service, ...)"]
        LocalBucket --> Downstream
    end
    
    Downstream --> Res["HTTP Response trả về Client kèm:\nX-Request-Id, X-RateLimit-* headers"]
```

---

## 3. Chi Tiết Các Bộ Lọc Toàn Cục (Global Filters)

### 3.1. Correlation ID & Access Logging
- **Class:** [`CorrelationIdGlobalFilter.java`](../../api-gateway/src/main/java/com/bf/gateway/filter/CorrelationIdGlobalFilter.java)
- **Cơ chế:**
  - Nếu client truyền header `X-Request-Id`, Gateway giữ nguyên; nếu không có, Gateway tự động sinh một mã `UUID` ngẫu nhiên.
  - Header này được chèn vào downstream request và phản hồi ngược lại cho client trong response header.
  - Khi hoàn tất request, filter ghi log có cấu trúc đo đạc chính xác thời gian thực thi (Latency theo đơn vị `ms`), phương thức HTTP, URI và mã trạng thái trả về.

### 3.2. Kiểm Soát An Toàn Yêu Cầu (Request Validation)
- **Class:** [`RequestValidationGlobalFilter.java`](../../api-gateway/src/main/java/com/bf/gateway/filter/RequestValidationGlobalFilter.java)
- **Các quy tắc kiểm tra:**
  1. **Chống Path Traversal:** Từ chối ngay lập tức các URI chứa chuỗi `..` hoặc `//` với mã lỗi `HTTP 400 Bad Request`.
  2. **Chặn Header Độc Hại:** Quét các ký tự điều khiển CRLF (`\r`, `\n`) hoặc mã kịch bản XSS `<script>` trong giá trị header.
  3. **Chặn Client trong danh sách đen:** Nếu request có header `X-Blocked-Client: true`, chặn với mã lỗi `HTTP 403 Forbidden`.
  4. **Giới hạn kích thước Body:** Chặn các request có header `Content-Length` lớn hơn **10 MB** với mã lỗi `HTTP 413 Content Too Large`.
  5. **Bắt buộc Content-Type:** Đối với các phương thức biến đổi dữ liệu (`POST`, `PUT`, `PATCH`) có gửi kèm body, bắt buộc phải có header `Content-Type`.

---

## 4. Cơ Chế Giới Hạn Tần Suất (Redis Token Bucket Rate Limiter)

### 4.1. Thuật toán & Cấu hình
- **Class:** [`RedisTokenBucketRateLimiter.java`](../../api-gateway/src/main/java/com/bf/gateway/ratelimit/RedisTokenBucketRateLimiter.java)
- **Nguyên lý:** Áp dụng thuật toán **Token Bucket** được thực thi bằng **Lua Script nguyên tử** trên Redis để đảm bảo tính an toàn trong môi trường chịu tải đồng thời cao:
  - `gateway.rate-limit.replenish-rate: 10` (Hồi phục 10 token mỗi giây).
  - `gateway.rate-limit.burst-capacity: 20` (Dung lượng tối đa chứa được 20 token, cho phép lượng request bùng phát tức thời).
- **Phân bổ theo Key (Key Resolver):** Được cấu hình tại [`KeyResolverConfig.java`](../../api-gateway/src/main/java/com/bf/gateway/ratelimit/KeyResolverConfig.java):
  - Phân tách theo địa chỉ IP của Client (`ipKeyResolver`).
  - Phân tách theo định danh người dùng nếu có header `X-User-Id` (`userKeyResolver`).

### 4.2. Các Header Tiêu Chuẩn Trả Về (Rate Limit Headers)
Mỗi phản hồi thành công hoặc bị giới hạn đều được bổ sung các header tiêu chuẩn RFC:
- `X-RateLimit-Remaining`: Số lượng token hiện còn trong bucket.
- `X-RateLimit-Replenish-Rate`: Tốc độ hồi phục token trên mỗi giây.
- `X-RateLimit-Burst-Capacity`: Sức chứa tối đa của bucket.
- `Retry-After: 1`: Thời gian chờ (giây) trước khi client được phép gửi lại request (khi bị `HTTP 429`).

### 4.3. Cơ Chế Phục Hồi Đàn Hồi (Zero-Downtime Fallback)
Một điểm mạnh quan trọng trong thiết kế kiến trúc là **không để Redis trở thành điểm lỗi đơn lẻ (Single Point of Failure)**:
- Nếu Redis gặp sự cố mạng, mất kết nối hoặc phản hồi quá thời gian timeout (cấu hình `timeout: 2000ms`), hệ thống sẽ bắt lỗi, ghi log cảnh báo và tự động chuyển đổi sang **In-Memory Token Bucket** cục bộ (sử dụng `AtomicLong` thread-safe).
- Gateway vẫn tiếp tục phục vụ bình thường mà không làm gián đoạn trải nghiệm của người dùng.

---

## 5. Cấu Hình Global CORS Cho Web Frontend

Tại [`api-gateway/src/main/resources/application.yml`](../../api-gateway/src/main/resources/application.yml#L66-L82), Gateway thiết lập cấu hình CORS toàn cục:

```yaml
globalcors:
  cors-configurations:
    '[/**]':
      allowedOrigins:
        - "http://localhost:3000"
        - "http://127.0.0.1:3000"
      allowedMethods:
        - GET
        - POST
        - PUT
        - DELETE
        - PATCH
        - OPTIONS
      allowedHeaders: "*"
      allowCredentials: true
      maxAge: 3600
```
Cấu hình này cho phép frontend Web (Vite SPA - xem bf-frontend-web) gọi API qua Gateway và duy trì cookie/header xác thực mà không bị chặn bởi chính sách Same-Origin Policy của trình duyệt.

---

## 6. Tập Hợp Tài Liệu OpenAPI (Swagger UI Tập Trung)

Nhờ tích hợp `springdoc-openapi-starter-webflux-ui`, các kỹ sư không cần truy cập từng port riêng lẻ của các microservice con mà chỉ cần mở:
- **Địa chỉ:** `http://localhost:8080/swagger-ui.html`
- **Cơ chế hoạt động:** 
  1. Khi người dùng chọn dropdown từ menu **Select a definition**:
     - `Auth Service`: gọi `/v3/api-docs/auth-service` $\rightarrow$ rewrite thành `/v3/api-docs` và forward sang `auth-service:8083`.
     - `Catalog Service`: gọi `/v3/api-docs/catalog-service` $\rightarrow$ rewrite thành `/v3/api-docs` và forward sang `catalog-service:8081`.
     - `Recipe Service`: gọi `/v3/api-docs/recipe-service` $\rightarrow$ rewrite thành `/v3/api-docs` và forward sang `recipe-service:8084`.
     - `Order Service`: gọi `/v3/api-docs/order-service` $\rightarrow$ rewrite thành `/v3/api-docs` và forward sang `order-service:8082`.
  2. Spec JSON được trả về và hiển thị trực quan trên giao diện Swagger UI tập trung của Gateway, cho phép thử nghiệm API có Bearer JWT Authorization ngay trên cùng một trang.

---

## 7. Bảng Định Tuyến Yêu Cầu Nghiệp Vụ (Dynamic Routing Matrix)

Được cấu hình bằng mã Java tại [`GatewayRoutesConfig.java`](../../api-gateway/src/main/java/com/bf/gateway/config/GatewayRoutesConfig.java) và khai báo dự phòng tại [`application.yml`](../../api-gateway/src/main/resources/application.yml):

| Route ID | Path Predicate | Service Đích | Biến Môi Trường Cấu Hình URL |
| :--- | :--- | :--- | :--- |
| `auth-service-api` | `/api/v1/auth`, `/api/v1/auth/**` | `auth-service` | `${AUTH_SERVICE_URL:http://localhost:8083}` |
| `catalog-service-api` | `/api/v1/products/**`, `/api/v1/categories/**` | `catalog-service` | `${CATALOG_SERVICE_URL:http://localhost:8081}` |
| `recipe-service-api` | `/api/v1/recipes`, `/api/v1/recipes/**` | `recipe-service` | `${RECIPE_SERVICE_URL:http://localhost:8084}` |
| `order-service-api` | `/api/v1/orders`, `/api/v1/orders/**` | `order-service` | `${ORDER_SERVICE_URL:http://localhost:8082}` |


