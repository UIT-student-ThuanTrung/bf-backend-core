# bf-backend-core

Mono-repo backend microservices cho Business Platform (`bf`), được xây dựng trên nền tảng **Spring Boot 4.x**, **Spring Cloud 2025.x**, **Java 21 (LTS)** và quản trị build bởi **Gradle Multi-project Build**.

---

## 📌 Cấu trúc dự án (Modules)

Hệ thống bao gồm các modules microservices và thư viện lõi dùng chung:
- `common-library`: Thư viện lõi dùng chung (Multi-tenancy context, BaseTenantEntity, BaseBranchEntity, Security Filters, Global Exceptions & ApiResponse)
- `api-gateway`: API Gateway trung tâm định tuyến request
- `auth-service`: Quản lý xác thực và phân quyền người dùng
- `catalog-service`: Quản lý thực đơn chuẩn hóa quan hệ (Category, Product, ProductVariant, OptionGroup, OptionItem)
- `order-service`: Quản lý đơn hàng
- `inventory-service`: Quản lý kho hàng và tồn kho
- `kitchen-service`: Quản lý chế biến / bếp
- `table-service`: Quản lý sơ đồ và trạng thái bàn
- `cashflow-service`: Quản lý dòng tiền và thanh toán
- `recipe-service`: Quản lý định lượng và công thức
- `ai-service`: Tích hợp các tính năng trí tuệ nhân tạo (AI)

---

## ⚙️ Yêu cầu môi trường

- **Java Development Kit (JDK)**: Java 21 (LTS). Hệ thống sử dụng Gradle Java Toolchain để tự động phát hiện và khóa cứng JDK 21 cho toàn bộ tác vụ biên dịch và thực thi.
- **Gradle**: Sử dụng sẵn **Gradle Wrapper** đi kèm trong dự án (không cần cài đặt Gradle riêng trên máy).

> **Lưu ý cú pháp lệnh**:
> - Trên **Linux / macOS**: dùng `./gradlew <task>`
> - Trên **Windows (CMD / PowerShell)**: dùng `.\gradlew.bat <task>` hoặc `gradlew <task>`

---

## 🛠️ Các lệnh CLI kiểm tra & Verify

### 1. Kiểm tra phiên bản Gradle Wrapper
```bash
# Linux/macOS
./gradlew -version

# Windows PowerShell
.\gradlew.bat -version
```

### 2. Verify Java Toolchains (Khóa cứng runtime Java 21)
Xác minh Gradle đã nhận diện đúng JDK 21 trên máy dev:
```bash
./gradlew javaToolchains
```

### 3. Xem danh sách toàn bộ subprojects
```bash
./gradlew projects
```

### 4. Kiểm tra dependencies của một service
```bash
./gradlew :auth-service:dependencies
```

---

## 🏗️ Lệnh Build & Test

### 1. Build toàn bộ mono-repo (bỏ qua unit test)
Dùng khi muốn kiểm tra tính toàn vẹn cú pháp và đóng gói nhanh toàn bộ 10 services:
```bash
./gradlew clean build -x test
```

### 2. Build toàn bộ mono-repo kèm chạy đầy đủ Tests
```bash
./gradlew clean build
```

### 3. Build riêng biệt một service cụ thể
```bash
# Cú pháp: ./gradlew :<service-name>:build
./gradlew :api-gateway:build
./gradlew :auth-service:build
```

### 4. Chạy Unit & Integration Tests
```bash
# Chạy test toàn bộ hệ thống
./gradlew test

# Chạy test cho một service cụ thể
./gradlew :order-service:test

# Chạy test kèm sinh báo cáo chi tiết
./gradlew :catalog-service:test --info
```

---

## 🚀 Lệnh chạy dự án (Run Service)

### 1. Chạy service trực tiếp bằng Gradle (`bootRun`)
Khởi chạy service trong môi trường phát triển:
```bash
# Cú pháp: ./gradlew :<service-name>:bootRun

# Ví dụ chạy API Gateway:
./gradlew :api-gateway:bootRun

# Ví dụ chạy Auth Service:
./gradlew :auth-service:bootRun
```

### 2. Chạy kèm Spring Active Profile
```bash
./gradlew :order-service:bootRun --args='--spring.profiles.active=dev'
```

### 3. Chạy từ file JAR đã đóng gói
Sau khi chạy `./gradlew :<service-name>:build`, file JAR khả thi sẽ nằm trong `<service-name>/build/libs/`:
```bash
java -jar api-gateway/build/libs/api-gateway-0.0.1-SNAPSHOT.jar
```

---

## 🐳 Cơ sở hạ tầng cục bộ (Local Infra)

### Ảnh sản phẩm trên Cloudflare R2 (tùy chọn)

#### Chạy trực tiếp bằng IntelliJ

1. Sao chép [mẫu cấu hình](catalog-service/config/application-local.yml.example) thành
   `catalog-service/config/application-local.yml` bên ngoài thư mục resources.
2. Điền Account ID vào endpoint, tên bucket private, Access Key ID và Secret Access Key
   có quyền Object Read & Write trên bucket QA. Chỉ chia sẻ mẫu trống khóa.
3. Chạy **BF local catalog-service** với profile `local`, working directory là thư mục gốc
   Backend và VM options TLS nội bộ của nhóm. Catalog tự dùng CA của JDK cho HTTPS đến R2.
   Nếu đã đặt `BF_PHOTOS_*` trong IntelliJ, các biến này sẽ ưu tiên hơn YAML.
4. Dùng tài khoản Owner tải ảnh món trong Admin, lưu và mở lại món trong POS.

Tệp này chỉ bổ sung cấu hình ảnh. Giữ cấu hình kết nối DB và xác thực local đang dùng.
Git bỏ qua tệp chứa khóa. Để tắt cấu hình này, di chuyển tệp ra ngoài thư mục config
và khởi động lại Catalog.

#### Chạy bằng launcher Windows

Trên Windows, chạy bộ launcher của nhóm một lần để chuẩn bị Catalog, JDK 21 và SDK S3.
Từ thư mục Backend, dùng PowerShell 7.4+ để cài phần mở rộng rồi cấu hình theo tài khoản Windows.

```powershell
pwsh -NoProfile -File ./infra/catalog-r2/install.ps1
../setup-r2.cmd
../restart-local.cmd catalog --no-browser
```

Giữ bucket Standard ở chế độ private. Tạo khóa S3 với quyền Object Read & Write giới hạn
trong bucket QA. Nhập Account ID, tên bucket, Access Key ID và Secret Access Key vào
trình thiết lập. Công cụ ghi, đọc và xóa một tệp thử trong `checks/` trước khi lưu khóa
bằng Windows DPAPI dưới `%LOCALAPPDATA%\BF-Platform`. Mỗi máy cần thiết lập riêng.

Launcher nạp cấu hình vào Catalog và ghép chứng chỉ local với các CA của JDK cho tiến trình này.
Kiểm tra bằng cách tải ảnh từ Admin và mở lại món trên POS. Khi chuyển kho, ảnh cũ cần
được sao chép riêng theo đúng đường dẫn tenant. Để quay về kho local, đổi tên tệp
`photos-r2.xml` của workspace trong thư mục cấu hình và khởi động lại Catalog.

### Docker Compose

Dự án cung cấp sẵn cấu hình Docker Compose trong thư mục [`infra/`](infra/):
```bash
# Khởi động các dịch vụ phụ trợ (PostgreSQL, Redis, Kafka, ...)
docker compose -f infra/docker-compose.yml up -d

# Tắt hạ tầng
docker compose -f infra/docker-compose.yml down
```

---

## 📚 Hệ thống Tài liệu API (OpenAPI) & Kiểm thử Hợp đồng (Contract Testing)


Hệ thống triển khai kiến trúc tài liệu API tập trung và kiểm thử tự động theo 3 trụ cột cốt lõi:

### 1. Code-first OpenAPI Documentation tại từng Microservice
- **Thư viện**: Sử dụng `springdoc-openapi-starter-webmvc-ui` (v2.8.5).
- **Endpoint Spec**: Mỗi service con tự động sinh và mở OpenAPI 3.0 spec tại `/v3/api-docs`.
- **CORS Config**: Cung cấp bean `CorsFilter` cho phép API Gateway và các client nội bộ fetch tài liệu docs mà không bị chặn cross-origin.
- **Metadata**: Định nghĩa qua `OpenApiConfig.java` với tiêu đề, mô tả và relative/gateway server URLs.
- **DTO Annotations**: Sử dụng `@Schema` trên DTO/Model và `@Operation`, `@ApiResponse` trên Controller để mô tả chi tiết schema request/response.

### 2. Swagger UI tập trung tại API Gateway
- **Cổng truy cập duy nhất**: Toàn bộ lập trình viên và người dùng chỉ cần mở:
  ```
  http://localhost:8080/swagger-ui.html
  ```
- **Tập hợp tài liệu**: API Gateway (`springdoc-openapi-starter-webflux-ui`) sử dụng cấu hình `springdoc.swagger-ui.urls` để gom tài liệu của các microservice vào một menu Dropdown duy nhất:
  - `Catalog Service`: `/v3/api-docs/catalog-service`
  - `Order Service`: `/v3/api-docs/order-service`
  - `Auth Service`: `/v3/api-docs/auth-service`
- **Định tuyến Gateway (Routing & Rewrite)**:
  - Route tài liệu: `/v3/api-docs/{service}` được Gateway rewrite thành `/v3/api-docs` rồi forward đến port của service con tương ứng.
  - Route nghiệp vụ: Các API test như `/api/v1/products/**` được forward trực tiếp sang microservice đích (`http://localhost:8081`).
  - Hỗ trợ Global CORS trên Gateway để test API trực tiếp từ Swagger UI.

### 3. Consumer-Driven Contract Testing (Spring Cloud Contract)
Hệ thống áp dụng Consumer-Driven Contract Testing để kiểm thử tính tương thích giữa API Gateway (Consumer) và các Microservice backend (Provider):
- **Phía Provider (`catalog-service`)**:
  - Định nghĩa hợp đồng tại `src/contractTest/resources/contracts/catalog/find_product_by_id.groovy`.
  - Sinh test case tự động: Plugin `org.springframework.cloud.contract` tự động sinh lớp `CatalogTest` kế thừa từ `BaseContractTest`.
  - Mock controller trong `BaseContractTest` bằng `RestAssuredMockMvc.standaloneSetup(productController)` để test độc lập logic controller.
  - Sinh và đóng gói stub: Task `verifierStubsJar` tạo file `catalog-service-0.0.1-SNAPSHOT-stubs.jar` chứa wiremock stubs.
  - Publish stub: Task `publishToMavenLocal` (hoặc publish lên Maven/Nexus/Artifactory) để các consumer tải về.
- **Phía Consumer (`api-gateway`)**:
  - Tích hợp `spring-cloud-starter-contract-stub-runner`.
  - Viết Integration Test (`CatalogGatewayContractIntegrationTest`) sử dụng `@AutoConfigureStubRunner` và cấu hình:
    ```properties
    stubrunner.ids=com.bf:catalog-service:+:stubs:8081
    stubrunner.stubs-mode=LOCAL
    ```
  - Stub Runner tự động dựng WireMock HTTP Server tại port `8081` và nạp các mapping từ stubs jar.
  - `WebTestClient` gửi request qua cổng Gateway, Gateway định tuyến đến WireMock stub và nhận về kết quả hợp lệ mà không cần chạy server thật hay kết nối database.

### 4. Bộ Lọc (Filters Pipeline) & Redis Token Bucket Rate Limiting
API Gateway được thiết lập bộ lọc nhiều tầng (Pre/Post Filters Pipeline) và cơ chế giới hạn tần suất yêu cầu:
- **Correlation ID & Access Logging (`CorrelationIdGlobalFilter`)**:
  - Tự động sinh `X-Request-Id` (UUID) nếu client không truyền, hoặc bảo lưu correlation ID sẵn có.
  - Truyền tiếp header xuống các downstream services và phản hồi ngược về client.
  - Tính toán chính xác request latency (ms) và ghi structured access log.
- **Bảo Mật & Kiểm Soát Request (`RequestValidationGlobalFilter`)**:
  - Chặn tấn công **Path Traversal** (`..`, `//`) -> Trả về `HTTP 400 Bad Request`.
  - Chặn **Malicious Injection / XSS / CRLF** trong headers -> Trả về `HTTP 400 Bad Request`.
  - Chặn **Blacklisted Client** (`X-Blocked-Client: true`) -> Trả về `HTTP 403 Forbidden`.
  - Giới hạn kích thước payload: chặn request vượt quá **10MB** -> Trả về `HTTP 413 Content Too Large`.
  - Ràng buộc dữ liệu: bắt buộc header `Content-Type` đối với mutating methods (POST, PUT, PATCH) có body -> Trả về `HTTP 400 Bad Request`.
- **Phân Tán Rate Limiting với Redis & Fallback Đàn Hồi (`RedisTokenBucketRateLimiter`)**:
  - Triển khai thuật toán **Token Bucket** qua Redis Reactive và Lua Script nguyên tử.
  - Cấu hình linh hoạt qua `application.yml` (`gateway.rate-limit.replenish-rate: 10`, `burst-capacity: 20`).
  - Hỗ trợ phân bổ theo IP (`ipKeyResolver`) và User ID (`userKeyResolver`).
  - Khi quá tải, Gateway phản hồi `HTTP 429 Too Many Requests` kèm đầy đủ headers tiêu chuẩn:
    - `X-RateLimit-Remaining`: Số token còn khả dụng trong bucket.
    - `X-RateLimit-Replenish-Rate`: Tốc độ hồi phục token mỗi giây.
    - `X-RateLimit-Burst-Capacity`: Dung lượng tối đa của bucket.
    - `Retry-After`: Thời gian chờ (giây) trước khi thử lại request.
  - **Zero Downtime Fallback**: Tự động chuyển đổi sang Local In-Memory Token Bucket thread-safe (`AtomicLong`) khi Redis offline hoặc timeout, đảm bảo Gateway không bị gián đoạn hoạt động.

---

## 🧪 Quy trình Build, Publish Stub & Chạy Test trong CI/CD

### Bước 1: Sinh Test & Kiểm thử Hợp đồng tại Provider
```bash
# Sinh các class test tự động từ file contract Groovy/YAML:
./gradlew :catalog-service:generateContractTests

# Thực thi kiểm thử hợp đồng:
./gradlew :catalog-service:contractTest
```

### Bước 2: Đóng gói và Publish Stubs của Provider
```bash
# Đóng gói file stubs JAR:
./gradlew :catalog-service:verifierStubsJar

# Xuất bản Stubs lên Local Maven Repository (~/.m2):
./gradlew :catalog-service:publishToMavenLocal
```

### Bước 3: Chạy Consumer Integration Test tại API Gateway
```bash
# Chạy integration test của Gateway (bao gồm Contract Testing, Filters Pipeline & Redis Rate Limiting):
./gradlew :api-gateway:test
```

### Bước 4: Chạy toàn bộ Test Suite trong CI/CD Pipeline
Trong pipeline CI (ví dụ: `.github/workflows/ci.yml`), các bước kiểm thử được tự động hóa hoàn toàn:
```bash
./gradlew test
```
Task `:api-gateway:test` đã được cấu hình tự động kích hoạt `:catalog-service:publishToMavenLocal`, đảm bảo luôn có stubs mới nhất mà không phụ thuộc vào trạng thái runtime của hệ thống.

docker compose --env-file infra/.env.prod -f infra/docker-compose.prod.yml --profile tunnel --profile access-verify start

docker restart bf-cloudflared
docker logs --since 2m bf-cloudflared 2>&1 | Select-String 'https://[a-z0-9-]+\.trycloudflare\.com'