# 🧪 SỔ TAY KIỂM THỬ TOÀN DIỆN HỆ THỐNG (END-TO-END TEST SUITE & MANUAL)

Tài liệu này cung cấp hướng dẫn đầy đủ, chi tiết từ A-Z về quy trình kiểm thử hệ thống microservices **Business Platform (`bf-backend-core`)**: từ các bước chuẩn bị môi trường, khởi chạy toàn bộ hạ tầng backend, danh mục công cụ kiểm thử, đến kịch bản kiểm thử chi tiết **tất cả các luồng nghiệp vụ** (End-to-End) và cách chạy bộ kiểm thử tự động (Unit / Integration / Contract Tests).

---

## 📑 Mục Lục Chi Tiết

1. [Tổng Quan Kiến Trúc & Chiến Lược Kiểm Thử](#-1-tổng-quan-kiến-trúc--chiến-lược-kiểm-thử)
   - [1.1. Kim tự tháp kiểm thử (Testing Pyramid)](#11-kim-tự-tháp-kiểm-thử-testing-pyramid)
   - [1.2. Hai chế độ kiểm thử hệ thống (Gateway vs Standalone)](#12-hai-chế-độ-kiểm-thử-hệ-thống)
   - [1.3. Ma trận cổng (Port Matrix) & Địa chỉ dịch vụ](#13-ma-trận-cổng-port-matrix--địa-chỉ-dịch-vụ)
2. [Quy Trình Khởi Chạy Backend Từ A-Z](#-2-quy-trình-khởi-chạy-backend-từ-a-z)
   - [2.1. Yêu cầu môi trường (Prerequisites)](#21-yêu-cầu-môi-trường-prerequisites)
   - [2.2. Bước 1: Khởi động Hạ tầng Docker](#22-bước-1-khởi-động-hạ-tầng-docker)
   - [2.3. Bước 2: Build & Đóng gói toàn bộ Monorepo](#23-bước-2-build--đóng-gói-toàn-bộ-monorepo)
   - [2.4. Bước 3: Khởi chạy các Microservices](#24-bước-3-khởi-chạy-các-microservices)
   - [2.5. Bước 4: Kiểm tra trạng thái sẵn sàng (Healthcheck)](#25-bước-4-kiểm-tra-trạng-thái-sẵn-sàng-healthcheck)
3. [Hệ Sinh Thái Công Cụ Kiểm Thử & Hướng Dẫn Sử Dụng](#-3-hệ-sinh-thái-công-cụ-kiểm-thử--hướng-dẫn-sử-dụng)
   - [3.1. Central Swagger UI (API Gateway - Port 8080)](#31-central-swagger-ui-api-gateway---port-8080)
   - [3.2. Direct Swagger UI (Từng Microservice)](#32-direct-swagger-ui-từng-microservice)
   - [3.3. Adminer Web UI (PostgreSQL GUI - Port 8085)](#33-adminer-web-ui-postgresql-gui---port-8085)
   - [3.4. RabbitMQ Management Dashboard (Port 15672)](#34-rabbitmq-management-dashboard-port-15672)
   - [3.5. Redis CLI (Giám sát Blacklist & Rate Limit)](#35-redis-cli-giám-sát-blacklist--rate-limit)
   - [3.6. cURL & REST Clients (Postman / Bruno / VS Code Thunder Client)](#36-curl--rest-clients-postman--bruno--vs-code-thunder-client)
   - [3.7. Bộ kiểm thử tự động Gradle (JUnit 5 / Spring Cloud Contract)](#37-bộ-kiểm-thử-tự-động-gradle)
4. [Kịch Bản Kiểm Thử Chi Tiết TẤT CẢ Các Luồng Nghiệp Vụ](#-4-kịch-bản-kiểm-thử-chi-tiết-tất-cả-các-luồng-nghiệp-vụ)
   - [Luồng 1: Đăng ký Gian hàng & Định danh (Tenant Onboarding & Resolution - US-01, US-03)](#luồng-1-đăng-ký-gian-hàng--định-danh-cửa-hàng-us-01-us-03)
   - [Luồng 2: Xác thực Chủ quán, Đổi gian hàng & Khôi phục mật khẩu (Owner Auth - US-20)](#luồng-2-xác-thực-chủ-quán-đổi-gian-hàng--khôi-phục-mật-khẩu-us-20)
   - [Luồng 3: Quản lý Nhân viên & Đăng nhập PIN Đa khách thuê (Staff Management - US-02)](#luồng-3-quản-lý-nhân-viên--đăng-nhập-pin-đa-khách-thuê-us-02)
   - [Luồng 4: Quản trị Thực đơn & Danh mục món ăn (Catalog Management - US-05)](#luồng-4-quản-trị-thực-đơn--danh-mục-món-ăn-us-05)
   - [Luồng 5: Định lượng Món ăn BOM & Khấu trừ kho dự kiến (Recipe Management)](#luồng-5-định-lượng-món-ăn-bom--khấu-trừ-kho-dự-kiến-recipe-management)
   - [Luồng 6: Quản trị Nền tảng & Xác thực 2 bước 2FA (Platform Super Admin - US-58)](#luồng-6-quản-trị-nền-tảng--xác-thực-2-bước-2fa-us-58)
   - [Luồng 7: Vành đai An ninh Gateway, Rate Limiting & Thu hồi Token](#luồng-7-vành-đai-an-ninh-gateway-rate-limiting--thu-hồi-token)
5. [Quy Trình Chạy Bộ Kiểm Thử Tự Động (Automated Testing with Gradle)](#-5-quy-trình-chạy-bộ-kiểm-thử-tự-động-automated-testing-with-gradle)
   - [5.1. Chạy Unit Test & Slice Test từng Service](#51-chạy-unit-test--slice-test-từng-service)
   - [5.2. Chạy Consumer-Driven Contract Testing](#52-chạy-consumer-driven-contract-testing)
   - [5.3. Chạy toàn bộ Mono-repo Test Suite](#53-chạy-toàn-bộ-mono-repo-test-suite)
   - [5.4. Xem báo cáo kiểm thử HTML Report](#54-xem-báo-cáo-kiểm-thử-html-report)
6. [Bảng Mã Lỗi Phổ Biến & Hướng Dẫn Khắc Phục (Troubleshooting & FAQs)](#-6-bảng-mã-lỗi-phổ-biến--hướng-dẫn-khắc-phục-troubleshooting--faqs)

---

## 🏛️ 1. Tổng Quan Kiến Trúc & Chiến Lược Kiểm Thử

### 1.1. Kim tự tháp kiểm thử (Testing Pyramid)

Hệ sinh thái `bf-backend-core` áp dụng chiến lược kiểm thử đa tầng:

```mermaid
flowchart TD
    E2E["End-to-End Testing (E2E)\nKiểm thử toàn diện qua API Gateway :8080\nSwagger UI, Postman, cURL, kịch bản nghiệp vụ liên service"]
    Contract["Consumer-Driven Contract Testing\nSpring Cloud Contract & WireMock\nKhớp hợp đồng giữa Gateway / Recipe và Provider Catalog"]
    Integration["Spring Boot Integration Tests\n@SpringBootTest, Testcontainers / H2, Security Filters, Hibernate Filter"]
    Unit["Unit Tests (Độc lập & Tốc độ mili-giây)\nJUnit 5, Mockito, AssertJ, UoM Conversion Engine, JWT Service"]

    Unit --> Integration --> Contract --> E2E
```

- **Unit Tests:** Kiểm tra logic thuật toán thuần túy (quy đổi đơn vị `DefaultUnitConversionEngine`, băm mã PIN BCrypt, kiểm định TOTP 2FA, giải mã JWT).
- **Integration Tests:** Xác thực dây nối Spring Boot context, bộ lọc bảo mật `InternalAuthFilter`, `TenantContextFilter`, `@PreAuthorize`, cơ chế ép điều kiện `tenant_id` của Hibernate `@Filter` và Flyway migration.
- **Contract Tests:** Bảo đảm phía Consumer (`api-gateway`, `recipe-service`) luôn tương thích với phía Provider (`catalog-service`) mà không cần khởi động server thật.
- **E2E / Manual Tests:** Xác nhận hành vi người dùng cuối thực tế (Chủ quán, Thu ngân, Bếp, Super Admin) qua Gateway hoặc từng service.

---

### 1.2. Hai chế độ kiểm thử hệ thống

| Đặc tính | Chế độ 1: Gateway E2E Mode (Khuyến nghị cho QA & Test tích hợp) | Chế độ 2: Direct Standalone Mode (Dành cho Dev code nhanh) |
| :--- | :--- | :--- |
| **Cổng tiếp nhận** | `http://localhost:8080` (API Gateway) | `http://localhost:8081` (Catalog), `:8083` (Auth), `:8084` (Recipe) |
| **Xác thực danh tính** | Client gửi `Authorization: Bearer <token>`. Gateway verify chữ ký RS256 qua JWKS, check Redis blacklist, gỡ bỏ header giả mạo. | Client gửi trực tiếp Bearer JWT tới service con. `InternalAuthFilter` fallback qua `JwtDirectAuthenticator` tự verify và trích xuất context. |
| **Bảo vệ nội bộ** | Gateway tự sinh và đính kèm `X-Internal-Secret: bf-internal-secret-token-2026`, `X-Tenant-Id`, `X-User-Role`, `X-User-Id`. | Không cần Gateway Secret. Token phải hợp lệ và mang đủ claims `tenant_id`, `role`, `sub`. |
| **Rate Limiting** | Hoạt động (Redis Token Bucket: 10 req/s, Burst 20 req/s). Trả `HTTP 429` khi quá tải. | Không kích hoạt (gọi trực tiếp vào Controller của service). |
| **Tài nguyên yêu cầu** | Toàn bộ hạ tầng Docker + Gateway + các service tham gia luồng. | Chỉ cần Database của service đó + Service đang dev. |

---

### 1.3. Ma trận cổng (Port Matrix) & Địa chỉ dịch vụ

| Dịch vụ / Container | Công nghệ | Cổng Host | Endpoint kiểm thử / Swagger | Database / Tài nguyên |
| :--- | :--- | :---: | :--- | :--- |
| **`api-gateway`** | Spring Cloud Gateway (WebFlux) | `8080` | [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html) | Chốt chặn an ninh & Gom Swagger |
| **`catalog-service`** | Spring Boot Web (MVC) | `8081` | [http://localhost:8081/swagger-ui.html](http://localhost:8081/swagger-ui.html) | `catalog_db` |
| **`order-service`** *(Roadmap)* | Spring Boot Web | `8082` | Đã cấu hình routing tại Gateway | `order_db` |
| **`auth-service`** | Spring Boot Web (JPA + Security) | `8083` | [http://localhost:8083/swagger-ui.html](http://localhost:8083/swagger-ui.html) | `auth_db` |
| **`recipe-service`** | Spring Boot Web (JPA + Security) | `8084` | [http://localhost:8084/swagger-ui.html](http://localhost:8084/swagger-ui.html) | `recipe_db` |
| **`bf-postgres`** | PostgreSQL 15 Alpine | `5432` | `localhost:5432` (User: `postgres` / `secretpassword`) | 4 database khởi tạo sẵn |
| **`bf-redis`** | Redis 7 Alpine | `6379` | `localhost:6379` | Token Bucket & Blacklist |
| **`bf-rabbitmq`** | RabbitMQ 3.12 Management | `5672` / `15672` | UI: [http://localhost:15672](http://localhost:15672) (`guest`/`guest`) | AMQP Message Broker |
| **`bf-adminer`** | Adminer Web UI | `8085` | [http://localhost:8085](http://localhost:8085) | Quản lý PostgreSQL qua Web |

---

## 🚀 2. Quy Trình Khởi Chạy Backend Từ A-Z

### 2.1. Yêu cầu môi trường (Prerequisites)

- **JDK:** Java 21 (LTS) trở lên (kiểm tra: `java -version`).
- **Docker & Docker Compose:** Đã cài đặt và đang chạy Docker Desktop/Daemon (kiểm tra: `docker compose version`).
- **Gradle:** Đã có sẵn Gradle Wrapper (`gradlew.bat` trên Windows, `./gradlew` trên Linux/macOS).

---

### 2.2. Bước 1: Khởi động Hạ tầng Docker

Mở Terminal tại thư mục gốc dự án:

```powershell
# Khởi chạy toàn bộ hạ tầng ngầm
docker compose -f infra/docker-compose.yml up -d
```

#### Kiểm tra trạng thái các container:
```powershell
docker compose -f infra/docker-compose.yml ps
```

*Kỳ vọng:* Cả 4 container (`bf-postgres`, `bf-redis`, `bf-rabbitmq`, `bf-adminer`) đều ở trạng thái `Up` hoặc `running`. File [`infra/init-databases.sql`](../infra/init-databases.sql) sẽ tự động tạo sẵn 4 cơ sở dữ liệu: `auth_db`, `catalog_db`, `order_db`, `recipe_db`.

---

### 2.3. Bước 2: Build & Đóng gói toàn bộ Monorepo

Biên dịch mã nguồn, kiểm tra cú pháp và sinh các file thực thi:

```powershell
# Trên Windows PowerShell:
.\gradlew.bat clean build -x test

# Trên Linux / macOS:
./gradlew clean build -x test
```

> [!TIP]
> Cờ `-x test` giúp bỏ qua bước chạy test tự động khi cần build nhanh để khởi động hệ thống. Sau khi build xong, các file `.jar` sẽ được tạo tại `<service-name>/build/libs/`.

---

### 2.4. Bước 3: Khởi chạy các Microservices

Để hệ thống hoạt động đồng bộ, hãy khởi chạy theo thứ tự ưu tiên:
1. `auth-service` (cung cấp endpoint cấp phát token và public key JWKS).
2. `catalog-service` & `recipe-service` (dịch vụ thực đơn và công thức định lượng).
3. `api-gateway` (cổng tiếp nhận trung tâm kết nối đến tất cả các service trên).

#### Lựa chọn 1: Khởi chạy trong các cửa sổ PowerShell riêng biệt (Khuyên dùng khi Debug)

- **Terminal 1 – Khởi chạy Auth Service (Port 8083):**
  ```powershell
  .\gradlew.bat :auth-service:bootRun
  ```
  *Chờ đến khi xuất hiện dòng:* `Started AuthServiceApplication in ... seconds`.

- **Terminal 2 – Khởi chạy Catalog Service (Port 8081):**
  ```powershell
  .\gradlew.bat :catalog-service:bootRun
  ```
  *Chờ đến khi xuất hiện dòng:* `Started CatalogServiceApplication in ... seconds`.

- **Terminal 3 – Khởi chạy Recipe Service (Port 8084):**
  ```powershell
  .\gradlew.bat :recipe-service:bootRun
  ```
  *Chờ đến khi xuất hiện dòng:* `Started RecipeServiceApplication in ... seconds`.

- **Terminal 4 – Khởi chạy Central API Gateway (Port 8080):**
  ```powershell
  .\gradlew.bat :api-gateway:bootRun
  ```
  *Chờ đến khi xuất hiện dòng:* `Netty started on port 8080`.

#### Lựa chọn 2: Lệnh 1-Click tự động mở 4 Terminal trên Windows PowerShell

Chạy khối lệnh sau để tự động khởi chạy đồng loạt 4 service:

```powershell
Start-Process powershell -ArgumentList "-NoExit", "-Command", ".\gradlew.bat :auth-service:bootRun"
Start-Process powershell -ArgumentList "-NoExit", "-Command", ".\gradlew.bat :catalog-service:bootRun"
Start-Process powershell -ArgumentList "-NoExit", "-Command", ".\gradlew.bat :recipe-service:bootRun"
Start-Process powershell -ArgumentList "-NoExit", "-Command", ".\gradlew.bat :api-gateway:bootRun"
```

#### Lựa chọn 3: Chạy trực tiếp từ file JAR đã build

```powershell
Start-Process java -ArgumentList "-jar auth-service/build/libs/auth-service-0.0.1-SNAPSHOT.jar"
Start-Process java -ArgumentList "-jar catalog-service/build/libs/catalog-service-0.0.1-SNAPSHOT.jar"
Start-Process java -ArgumentList "-jar recipe-service/build/libs/recipe-service-0.0.1-SNAPSHOT.jar"
Start-Process java -ArgumentList "-jar api-gateway/build/libs/api-gateway-0.0.1-SNAPSHOT.jar"
```

---

### 2.5. Bước 4: Kiểm tra trạng thái sẵn sàng (Healthcheck)

Kiểm tra kết nối và các cổng lắng nghe:

```powershell
# 1. Kiểm tra API Gateway gom Swagger
curl -i http://localhost:8080/v3/api-docs/auth-service

# 2. Kiểm tra JWKS Public Key từ Auth Service
curl -i http://localhost:8083/.well-known/jwks.json

# 3. Kiểm tra Catalog Service
curl -i http://localhost:8081/v3/api-docs

# 4. Kiểm tra Recipe Service
curl -i http://localhost:8084/v3/api-docs
```

Nếu tất cả các lệnh trên trả về `HTTP/1.1 200 OK` kèm nội dung JSON hợp lệ, hệ thống backend đã sẵn sàng 100% để thực hiện kiểm thử!

---

## 🛠️ 3. Hệ Sinh Thái Công Cụ Kiểm Thử & Hướng Dẫn Sử Dụng

### 3.1. Central Swagger UI (API Gateway - Port 8080)

- **Địa chỉ:** [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html)
- **Cách dùng:** 
  1. Mở menu thả xuống **Select a definition** ở góc trên cùng bên phải màn hình.
  2. Chọn service cần kiểm thử:
     - `Auth Service`: Đăng ký, đăng nhập chủ quán, PIN nhân viên, khôi phục mật khẩu, Super Admin 2FA.
     - `Catalog Service`: Quản lý danh mục và thực đơn món ăn.
     - `Recipe Service`: Công thức định lượng nguyên liệu BOM, tính toán trừ kho dự kiến.
  3. Mọi request gửi đi từ giao diện này đều tự động đi qua Gateway (cổng `8080`), được kiểm tra Rate Limiting và gắn header bảo vệ nội bộ.
  4. Để test các API cần xác thực: Nhấn nút **Authorize** 🔓 ở đầu nhóm endpoint, nhập: `Bearer <access_token>` và nhấn **Authorize**.

---

### 3.2. Direct Swagger UI (Từng Microservice)

Dành cho kiểm thử trực tiếp tính năng của từng service mà không muốn qua Gateway:
- **Auth Service:** [http://localhost:8083/swagger-ui.html](http://localhost:8083/swagger-ui.html)
- **Catalog Service:** [http://localhost:8081/swagger-ui.html](http://localhost:8081/swagger-ui.html)
- **Recipe Service:** [http://localhost:8084/swagger-ui.html](http://localhost:8084/swagger-ui.html)

---

### 3.3. Adminer Web UI (PostgreSQL GUI - Port 8085)

- **Địa chỉ:** [http://localhost:8085](http://localhost:8085)
- **Thông số đăng nhập:**
  - **Hệ thống (System):** `PostgreSQL`
  - **Máy chủ (Server):** `bf-postgres` (hoặc `localhost` nếu dùng DBeaver / DataGrip)
  - **Tài khoản / Mật khẩu:** `postgres` / `secretpassword`
  - **Cơ sở dữ liệu (Database):** Nhập tên database cần xem: `auth_db`, `catalog_db`, `recipe_db`, hoặc `order_db`.
- **Ứng dụng kiểm thử:**
  - Xác nhận bản ghi sau khi gọi API tạo dữ liệu.
  - Kiểm tra trường `tenant_id` có được `TenantEntityListener` tự động gán chuẩn xác hay không.
  - Xem cột `password_hash` xem đã được BCrypt băm hay chưa.
  - Kiểm tra bảng `platform_audit_logs` sau các thao tác quản trị Super Admin.

---

### 3.4. RabbitMQ Management Dashboard (Port 15672)

- **Địa chỉ:** [http://localhost:15672](http://localhost:15672)
- **Tài khoản:** `guest` | **Mật khẩu:** `guest`
- **Ứng dụng kiểm thử:** Giám sát các Queue và Exchange phát sinh sự kiện liên service (như `order-created`, `bom-deduction`).

---

### 3.5. Redis CLI (Giám sát Blacklist & Rate Limit)

Sử dụng terminal để truy cập trực tiếp vào container Redis:

```powershell
docker exec -it bf-redis redis-cli
```

Các lệnh hữu ích khi kiểm thử:
```redis
# 1. Xem tất cả các key đang lưu trong Redis
KEYS *

# 2. Kiểm tra token đã bị đưa vào Blacklist sau khi gọi logout chưa
KEYS blacklist:token:*

# 3. Xem thời gian sống còn lại của token bị thu hồi (TTL theo giây)
TTL blacklist:token:<jti-uuid>

# 4. Kiểm tra số token bucket còn lại của rate limiter theo IP client
KEYS request_rate_limiter.*
```

---

### 3.6. cURL & REST Clients (Postman / Bruno / VS Code Thunder Client)

Khi kiểm thử qua cURL hoặc các công cụ như Postman, hãy cấu hình các biến môi trường:
- `BASE_URL`: `http://localhost:8080` (hoặc port trực tiếp của service).
- `TOKEN`: Chuỗi access token RSA-256 JWT nhận được sau khi đăng nhập.
- `TENANT_ID`: UUID của gian hàng hiện tại.

Quy chuẩn Header bắt buộc:
```http
Authorization: Bearer {{TOKEN}}
X-Tenant-Id: {{TENANT_ID}}
Content-Type: application/json
```

---

### 3.7. Bộ kiểm thử tự động Gradle

- Tích hợp sẵn JUnit 5, Mockito, AssertJ, Spring Cloud Contract.
- Hỗ trợ chạy từng tầng test độc lập hoặc chạy toàn bộ dự án từ dòng lệnh (xem chi tiết tại [Mục 5](#-5-quy-trình-chạy-bộ-kiểm-thử-tự-động-automated-testing-with-gradle)).

---

## 📋 4. Kịch Bản Kiểm Thử Chi Tiết TẤT CẢ Các Luồng Nghiệp Vụ

---

### Luồng 1: Đăng ký Gian hàng & Định danh Cửa hàng (US-01, US-03)

#### Bối cảnh:
Mô phỏng quy trình một khách hàng mới đăng ký tài khoản chủ quán SaaS (Bước 1), khởi tạo gian hàng đầu tiên (Bước 2), mở thêm chi nhánh thứ hai (Multi-Store), và thiết bị bán hàng POS tại quầy thực hiện định danh cửa hàng qua mã code.

```mermaid
sequenceDiagram
    autonumber
    actor Owner as Chủ Quán (Frontend)
    participant GW as api-gateway :8080
    participant Auth as auth-service :8083
    participant DB as PostgreSQL (auth_db)

    Note over Owner, DB: BƯỚC 1: ĐĂNG KÝ TÀI KHOẢN CÁ NHÂN
    Owner ->> GW: POST /api/v1/auth/registration/account\n{email, phone, fullName}
    GW ->> Auth: Forward request
    Auth ->> DB: INSERT users (status='PENDING_STORE')
    Auth -->> Owner: 201 Created (userId: ownerId)

    Note over Owner, DB: BƯỚC 2: KHỞI TẠO CỬA HÀNG ĐẦU TIÊN
    Owner ->> GW: POST /api/v1/auth/registration/store\n{ownerId, tenantCode: 'trasuatac', password}
    GW ->> Auth: Forward request
    Auth ->> DB: INSERT tenants (tenant_code='trasuatac')
    Auth ->> DB: UPDATE users (tenant_id=tenantId, status='ACTIVE', role='OWNER')
    Auth -->> Owner: 201 Created (tenantId, status: 'ACTIVE')

    Note over Owner, DB: BƯỚC 3: MÁY POS ĐỊNH DANH CỬA HÀNG (RESOLVE)
    Owner ->> GW: POST /api/v1/auth/tenants/resolve\n{tenantCode: 'trasuatac'}
    GW ->> Auth: Forward request
    Auth ->> DB: SELECT tenant WHERE tenant_code='trasuatac' AND status='ACTIVE'
    Auth -->> Owner: 200 OK (tenantId, tenantCode, tenantName)
```

---

#### 1.1. Đăng ký tài khoản chủ quán
- **API:** `POST /api/v1/auth/registration/account`
- **Swagger:** `Auth Service` > `Tenant Registration` > `POST /api/v1/auth/registration/account`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/registration/account `
    -H "Content-Type: application/json" `
    -d '{
      "email": "chuanquana@gmail.com",
      "phone": "0901111111",
      "fullName": "Nguyễn Văn Chủ Quán A"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created`. Response chứa:
  ```json
  {
    "status": 201,
    "message": "Owner account created successfully. Please set up your store.",
    "data": {
      "userId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
      "email": "chuanquana@gmail.com",
      "phone": "0901111111",
      "fullName": "Nguyễn Văn Chủ Quán A",
      "status": "PENDING_STORE"
    }
  }
  ```
  *(Lưu lại giá trị `userId` này thành `OWNER_ID_A`)*.

---

#### 1.2. Khởi tạo gian hàng & mật khẩu chủ quán
- **API:** `POST /api/v1/auth/registration/store`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/registration/store `
    -H "Content-Type: application/json" `
    -d '{
      "ownerId": "<DÁN_OWNER_ID_A>",
      "tenantCode": "trasuatac",
      "tenantName": "Trà Sữa Tắc Cơ Sở 1",
      "password": "Password123"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created`. Response chứa:
  ```json
  {
    "status": 201,
    "message": "Store registered successfully. Your account is now active.",
    "data": {
      "tenantId": "11111111-1111-1111-1111-111111111111",
      "tenantCode": "trasuatac",
      "tenantName": "Trà Sữa Tắc Cơ Sở 1",
      "status": "ACTIVE"
    }
  }
  ```
  *(Lưu lại giá trị `tenantId` này thành `TENANT_ID_A`)*.

---

#### 1.3. Mở thêm chi nhánh 2 cho cùng chủ quán (Multi-Store)
- **API:** `POST /api/v1/auth/registration/store`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/registration/store `
    -H "Content-Type: application/json" `
    -d '{
      "ownerId": "<DÁN_OWNER_ID_A>",
      "tenantCode": "trasuatac-cn2",
      "tenantName": "Trà Sữa Tắc - Chi Nhánh 2",
      "password": "Password123"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created`. Tạo thành công gian hàng thứ hai gắn với cùng một `owner_id`.

---

#### 1.4. Tra cứu & Định danh cửa hàng trên thiết bị POS/KDS (Tenant Resolution)
- **API:** `POST /api/v1/auth/tenants/resolve`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/tenants/resolve `
    -H "Content-Type: application/json" `
    -d '{
      "tenantCode": "trasuatac"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về `tenantId` và `tenantName` để máy POS lưu vào LocalStorage phục vụ các bước đăng nhập ca làm việc tiếp theo.

---

### Luồng 2: Xác thực Chủ quán, Đổi gian hàng & Khôi phục mật khẩu (US-20)

#### 2.1. Đăng nhập chủ quán trên Web Admin
- **API:** `POST /api/v1/auth/login`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/login `
    -H "Content-Type: application/json" `
    -d '{
      "email": "chuanquana@gmail.com",
      "password": "Password123"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`.
  - Trả về `accessToken` RSA-256 JWT, `tenantId` đang kích hoạt mặc định.
  - Danh sách `stores` chứa tất cả các chi nhánh mà chủ quán này đang sở hữu.
  *(Lưu `accessToken` này thành `OWNER_TOKEN`)*.

---

#### 2.2. Chuyển đổi ngữ cảnh gian hàng làm việc (Switch Tenant)
- **API:** `POST /api/v1/auth/switch-tenant`
- **Headers:** `Authorization: Bearer <OWNER_TOKEN>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/switch-tenant `
    -H "Authorization: Bearer <DÁN_OWNER_TOKEN>" `
    -H "Content-Type: application/json" `
    -d '{
      "targetTenantId": "<DÁN_TENANT_ID_CHI_NHÁNH_2>"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Cấp mới một JWT mang claim `tenant_id` là chi nhánh 2, giúp chủ quán chuyển bàn làm việc tức thì mà không cần nhập lại mật khẩu.

---

#### 2.3. Yêu cầu khôi phục mật khẩu (Forgot Password - Chống dò quét Anti-Enumeration)
- **API:** `POST /api/v1/auth/forgot-password`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/forgot-password `
    -H "Content-Type: application/json" `
    -d '{
      "email": "chuanquana@gmail.com"
    }'
  ```
- **Kỳ vọng:** Luôn trả về `HTTP/1.1 200 OK` với thông báo trung tính kể cả khi email không tồn tại trong hệ thống (bảo mật tuyệt đối chống dò quét tài khoản).
- **Kiểm tra Token sinh ra:** Mở Adminer (`http://localhost:8085` > `auth_db` > bảng `password_reset_tokens`) để lấy chuỗi `token` vừa sinh.

---

#### 2.4. Kiểm tra tính hợp lệ của Token đặt lại mật khẩu
- **API:** `GET /api/v1/auth/reset-password/validate?token=<TOKEN_RESET>`
- **cURL:**
  ```powershell
  curl -i -X GET "http://localhost:8080/api/v1/auth/reset-password/validate?token=<TOKEN_TRONG_DB>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK` kèm `valid: true`.

---

#### 2.5. Đặt lại mật khẩu mới
- **API:** `POST /api/v1/auth/reset-password`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/reset-password `
    -H "Content-Type: application/json" `
    -d '{
      "token": "<TOKEN_TRONG_DB>",
      "newPassword": "NewPassword@2026"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Mật khẩu được cập nhật hash mới. Toàn bộ các phiên đăng nhập cũ trên mọi thiết bị lập tức bị vô hiệu hóa.

---

#### 2.6. Kiểm thử khóa tài khoản khi nhập sai quá 5 lần (Brute-force Lockout)
1. Gửi request `POST /api/v1/auth/login` với mật khẩu sai liên tục 5 lần.
2. Tại lần thứ 6: Hệ thống trả về `HTTP/1.1 401 Unauthorized` kèm thông báo tài khoản bị tạm khóa trong 15 phút (`Account is temporarily locked due to too many failed attempts`).

---

### Luồng 3: Quản lý Nhân viên & Đăng nhập PIN Đa khách thuê (US-02)

#### Bối cảnh:
Mô phỏng 2 gian hàng cạnh tranh:
- **Quán A:** Trà Sữa Tắc (`TENANT_ID_A`)
- **Quán B:** Phở Gia Truyền (`TENANT_ID_B`)
Xác minh 3 nguyên tắc: Nhân viên đăng nhập bằng mã PIN 4 số; Cô lập Namespace (cùng username `thuong`); Ngăn chặn triệt để hành vi truy cập chéo giữa 2 quán.

```mermaid
sequenceDiagram
    autonumber
    actor QA as Tester (cURL / Swagger)
    participant Auth as auth-service :8083
    participant DB as PostgreSQL (auth_db)

    Note over QA, DB: 1. Tạo nhân viên "thuong" Quán A (PIN: 1234)
    QA ->> Auth: POST /api/v1/auth/staffs\nX-Tenant-Id: TENANT_A\nBody: {username: "thuong", pin: "1234", role: "CASHIER"}
    Auth ->> DB: INSERT users (tenant_id = TENANT_A, username = 'thuong')
    Auth -->> QA: 201 Created

    Note over QA, DB: 2. Tạo nhân viên "thuong" Quán B (PIN: 5678)
    QA ->> Auth: POST /api/v1/auth/staffs\nX-Tenant-Id: TENANT_B\nBody: {username: "thuong", pin: "5678", role: "CASHIER"}
    Auth ->> DB: INSERT users (tenant_id = TENANT_B, username = 'thuong')
    Auth -->> QA: 201 Created (Namespace cô lập thành công!)

    Note over QA, DB: 3. Đăng nhập đúng Quán A
    QA ->> Auth: POST /api/v1/auth/staffs/login\nX-Tenant-Id: TENANT_A\nBody: {username: "thuong", pin: "1234"}
    Auth -->> QA: 200 OK + JWT Token

    Note over QA, DB: 4. Tấn công truy cập chéo: Dùng PIN Quán A vào Header Quán B
    QA ->> Auth: POST /api/v1/auth/staffs/login\nX-Tenant-Id: TENANT_B\nBody: {username: "thuong", pin: "1234"}
    Auth ->> DB: Query WHERE tenant_id = TENANT_B AND username = 'thuong'
    Auth -->> QA: 401 Unauthorized ("Invalid username or PIN")
```

---

#### 3.1. Tạo nhân viên thu ngân `thuong` tại Quán A
- **API:** `POST /api/v1/auth/staffs`
- **Headers:** `Authorization: Bearer <OWNER_TOKEN>`, `X-Tenant-Id: <TENANT_ID_A>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/staffs `
    -H "Authorization: Bearer <DÁN_OWNER_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>" `
    -H "Content-Type: application/json" `
    -d '{
      "username": "thuong",
      "pin": "1234",
      "fullName": "Nguyễn Thị Thương - Quán A",
      "role": "CASHIER"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created`. Nhân viên được tạo với `roleCode: "CASHIER"`.

---

#### 3.2. Kiểm thử cô lập Namespace: Tạo cùng username `thuong` cho Quán B
*(Giả sử bạn đã khởi tạo thêm Quán B có mã `TENANT_ID_B`)*
- **API:** `POST /api/v1/auth/staffs`
- **Headers:** `Authorization: Bearer <OWNER_TOKEN_B>`, `X-Tenant-Id: <TENANT_ID_B>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/staffs `
    -H "Authorization: Bearer <DÁN_OWNER_TOKEN_B>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_B>" `
    -H "Content-Type: application/json" `
    -d '{
      "username": "thuong",
      "pin": "5678",
      "fullName": "Trần Văn Thương - Quán B",
      "role": "CASHIER"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created` thành công! Không xảy ra lỗi trùng lặp `409 Conflict` vì Unique Index được đánh theo cặp `(tenant_id, LOWER(username))`.

---

#### 3.3. Đăng nhập nhân viên ca làm việc Quán A
- **API:** `POST /api/v1/auth/staffs/login`
- **Headers:** `X-Tenant-Id: <TENANT_ID_A>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/staffs/login `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>" `
    -H "Content-Type: application/json" `
    -d '{
      "username": "thuong",
      "pin": "1234"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về `accessToken` RSA-256 chứa claim `role: "CASHIER"`, `tenant_id: "<TENANT_ID_A>"`.
  *(Lưu token này thành `STAFF_TOKEN`)*.

---

#### 3.4. Kiểm thử Chặn Truy Cập Chéo (Cross-tenant Data Isolation)
Gửi username và mã PIN của Quán A (`1234`), nhưng cố tình gắn Header `X-Tenant-Id` của Quán B (`TENANT_ID_B`):
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/staffs/login `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_B>" `
    -H "Content-Type: application/json" `
    -d '{
      "username": "thuong",
      "pin": "1234"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 401 Unauthorized` (`"Invalid username or PIN"`).
- **Phân tích cơ chế:** `TenantFilterAspect` kích hoạt Hibernate Filter `WHERE tenant_id = TENANT_ID_B`. Tại Quán B, PIN của `thuong` là `5678`, do đó câu lệnh SQL hoàn toàn không khớp bản ghi Quán A. Hành vi xâm nhập chéo bị chặn 100%!

---

#### 3.5. Kiểm thử định dạng Tenant Header không hợp lệ
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/staffs/login `
    -H "X-Tenant-Id: ma-quan-khong-phai-uuid" `
    -H "Content-Type: application/json" `
    -d '{"username": "thuong", "pin": "1234"}'
  ```
- **Kỳ vọng:** `HTTP/1.1 400 Bad Request` kèm thông báo: `"Invalid X-Tenant-Id format. Must be a valid UUID."`.

---

### Luồng 4: Quản trị Thực đơn & Danh mục món ăn (US-05)

#### 4.1. Tạo mới danh mục món ăn
- **API:** `POST /api/v1/categories`
- **Headers:** `Authorization: Bearer <OWNER_TOKEN>`, `X-Tenant-Id: <TENANT_ID_A>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/categories `
    -H "Authorization: Bearer <DÁN_OWNER_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>" `
    -H "Content-Type: application/json" `
    -d '{
      "categoryCode": "DM-TRASUA",
      "categoryName": "Trà Sữa Tươi",
      "description": "Các món trà sữa pha chế từ lá trà nguyên chất",
      "displayOrder": 1
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created`. Nhận về `id` của danh mục (`CATEGORY_ID`).

---

#### 4.2. Lấy danh sách danh mục của quán
- **API:** `GET /api/v1/categories`
- **Headers:** `Authorization: Bearer <STAFF_TOKEN>`, `X-Tenant-Id: <TENANT_ID_A>`
- **cURL:**
  ```powershell
  curl -i -X GET http://localhost:8080/api/v1/categories `
    -H "Authorization: Bearer <DÁN_STAFF_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về mảng danh mục được sắp xếp theo `displayOrder`.

---

#### 4.3. Tạo món ăn mới kèm cấu hình JSONB Options (Size, Topping, Đường, Đá)
- **API:** `POST /api/v1/products`
- **Headers:** `Authorization: Bearer <OWNER_TOKEN>`, `X-Tenant-Id: <TENANT_ID_A>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/products `
    -H "Authorization: Bearer <DÁN_OWNER_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>" `
    -H "Content-Type: application/json" `
    -d '{
      "categoryId": "<DÁN_CATEGORY_ID>",
      "productCode": "SP-TRASUATAC",
      "productName": "Trà Sữa Tắc Đặc Biệt",
      "price": 35000.0,
      "unit": "Ly",
      "imageUrl": "https://cdn.example.com/trasuatac.jpg",
      "isTopping": false,
      "optionsConfig": {
        "sizes": [
          {"code": "M", "name": "Size Vừa", "priceAdjustment": 0},
          {"code": "L", "name": "Size Lớn", "priceAdjustment": 6000}
        ],
        "sugarLevels": [0, 30, 50, 70, 100],
        "iceLevels": [0, 50, 100]
      }
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created`. Nhận về `id` của món ăn (`PRODUCT_ID`).

---

#### 4.4. Tra cứu chi tiết món ăn theo ID
- **API:** `GET /api/v1/products/{id}`
- **cURL:**
  ```powershell
  curl -i -X GET http://localhost:8080/api/v1/products/<DÁN_PRODUCT_ID> `
    -H "Authorization: Bearer <STAFF_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về đầy đủ thông tin món ăn và optionsConfig dạng JSONB.

---

#### 4.5. Đổi trạng thái kinh doanh của món ăn (Tạm hết hàng)
- **API:** `PATCH /api/v1/products/{id}/status`
- **cURL:**
  ```powershell
  curl -i -X PATCH http://localhost:8080/api/v1/products/<DÁN_PRODUCT_ID>/status `
    -H "Authorization: Bearer <OWNER_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>" `
    -H "Content-Type: application/json" `
    -d '{
      "status": "OUT_OF_STOCK"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trạng thái chuyển thành `OUT_OF_STOCK`, máy POS lập tức ẩn hoặc làm mờ món ăn này.

---

### Luồng 5: Định lượng Món ăn BOM & Khấu trừ kho dự kiến (Recipe Management)

#### Bối cảnh:
Mô hình **Two-Phase Atomic Execution Pattern** tại `recipe-service`: 
- Kiểm tra món ăn tại `catalog-service`
- Tra cứu đơn vị lưu kho nguyên liệu tại `inventory-service`
- Tự động quy đổi đơn vị pha chế sang đơn vị lưu kho qua `DefaultUnitConversionEngine`
- Lưu trữ công thức nguyên tử và tính toán khấu trừ kho khi bán $N$ phần ăn.

---

#### 5.1. Thiết lập bảng định lượng công thức món ăn (BOM)
- **API:** `POST /api/v1/recipes/products/{productId}`
- **Headers:** `Authorization: Bearer <OWNER_TOKEN>`, `X-Tenant-Id: <TENANT_ID_A>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/recipes/products/<DÁN_PRODUCT_ID> `
    -H "Authorization: Bearer <DÁN_OWNER_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>" `
    -H "Content-Type: application/json" `
    -d '{
      "items": [
        {
          "rawMaterialId": "e00a119b-acae-4928-ba3a-6b84c1189f01",
          "quantity": 30.0,
          "unit": "g",
          "customFactor": null
        },
        {
          "rawMaterialId": "e00a119b-acae-4928-ba3a-6b84c1189f02",
          "quantity": 150.0,
          "unit": "ml",
          "customFactor": null
        }
      ]
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về `RecipeDetailDto` chứa danh sách nguyên liệu, hệ số quy đổi `conversionFactor`, và lượng tương đương lưu kho `stockEquivalentQuantity` (Ví dụ: `30g` quy đổi sang `0.03 kg`).

---

#### 5.2. Tra cứu chi tiết công thức định lượng
- **API:** `GET /api/v1/recipes/products/{productId}`
- **cURL:**
  ```powershell
  curl -i -X GET http://localhost:8080/api/v1/recipes/products/<DÁN_PRODUCT_ID> `
    -H "Authorization: Bearer <STAFF_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về chi tiết công thức để đầu bếp hoặc quầy pha chế tham khảo.

---

#### 5.3. Tính toán dự toán trừ kho khi bán N phần món ăn (Deduction Preview)
- **API:** `GET /api/v1/recipes/products/{productId}/deductions?quantity=3`
- **cURL:**
  ```powershell
  curl -i -X GET "http://localhost:8080/api/v1/recipes/products/<DÁN_PRODUCT_ID>/deductions?quantity=3" `
    -H "Authorization: Bearer <STAFF_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về mảng các nguyên liệu cần trừ trong kho tương ứng cho 3 ly:
  - Cốt trà: $30\text{g} \times 3 = 90\text{g} = 0.09\text{ kg}$.
  - Sữa tươi: $150\text{ml} \times 3 = 450\text{ml} = 0.45\text{ lít}$.

---

#### 5.4. Kiểm thử lỗi lệch nhóm đơn vị đo (Incompatible UoM)
Gửi công thức yêu cầu nguyên liệu đường lưu kho theo `kg` nhưng định lượng theo đơn vị thể tích `ml` (không thể tự quy đổi nếu không có mật độ):
- **cURL:** Gửi body chứa `unit: "ml"` cho nguyên liệu có `stockUnit: "kg"`.
- **Kỳ vọng:** `HTTP/1.1 422 Unprocessable Entity` (`IncompatibleUnitException`).

---

#### 5.5. Kiểm thử lỗi trùng lặp nguyên liệu trong cùng công thức
Gửi danh sách `items` chứa 2 phần tử có cùng một `rawMaterialId`:
- **Kỳ vọng:** `HTTP/1.1 409 Conflict` (`DuplicateRecipeItemException`).

---

### Luồng 6: Quản trị Nền tảng & Xác thực 2 bước 2FA (Platform Super Admin - US-58)

#### Bối cảnh:
Dành riêng cho Quản trị viên hệ thống SaaS (`SUPER_ADMIN`). Bắt buộc qua 2 bước xác thực (Mật khẩu + mã TOTP 6 số từ Google Authenticator). Hỗ trợ khóa/mở khóa gian hàng và cấp quyền ủy quyền hỗ trợ khẩn cấp (Support Access Impersonation).

---

#### 6.1. Đăng nhập Super Admin Chặng 1
- **API:** `POST /api/v1/platform/auth/login`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/platform/auth/login `
    -H "Content-Type: application/json" `
    -d '{
      "usernameOrEmail": "admin@platform.com",
      "password": "AdminPassword123"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về `tempToken` và `require2Fa: true`.

---

#### 6.2. Thiết lập 2FA Authenticator (Setup 2FA)
*(Nếu tài khoản admin chưa kích hoạt 2FA)*
- **API:** `POST /api/v1/platform/auth/2fa/setup`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/platform/auth/2fa/setup `
    -H "Content-Type: application/json" `
    -d '{
      "tempToken": "<DÁN_TEMP_TOKEN>"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về `secret` (Base32) và `qrCodeUri` (để quét vào app Google Authenticator).

---

#### 6.3. Xác thực mã 2FA Chặng 2 (Verify TOTP Code)
- **API:** `POST /api/v1/platform/auth/verify-2fa`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/platform/auth/verify-2fa `
    -H "Content-Type: application/json" `
    -d '{
      "tempToken": "<DÁN_TEMP_TOKEN>",
      "totpCode": "123456"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Cấp phát `accessToken` RSA-256 chính thức có `role: "SUPER_ADMIN"`.
  *(Lưu token này thành `ADMIN_TOKEN`)*.

---

#### 6.4. Tra cứu danh sách và chỉ số gian hàng toàn hệ thống
- **API:** `GET /api/v1/platform/tenants/metrics`
- **Headers:** `Authorization: Bearer <ADMIN_TOKEN>`
- **cURL:**
  ```powershell
  curl -i -X GET http://localhost:8080/api/v1/platform/tenants/metrics `
    -H "Authorization: Bearer <DÁN_ADMIN_TOKEN>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về tổng số gian hàng `totalTenants`, số lượng `activeTenants`, `suspendedTenants`.

---

#### 6.5. Khóa gian hàng khẩn cấp (Lock Tenant)
- **API:** `PUT /api/v1/platform/tenants/{tenantId}/status`
- **Headers:** `Authorization: Bearer <ADMIN_TOKEN>`
- **cURL:**
  ```powershell
  curl -i -X PUT http://localhost:8080/api/v1/platform/tenants/<DÁN_TENANT_ID_A>/status `
    -H "Authorization: Bearer <DÁN_ADMIN_TOKEN>" `
    -H "Content-Type: application/json" `
    -d '{
      "status": "SUSPENDED",
      "reason": "Vi phạm chính sách thanh toán phí nền tảng"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Gian hàng bị chuyển trạng thái `SUSPENDED`. Ngay sau đó, nếu nhân viên Quán A gọi login sẽ bị chặn ngay lập tức (`Store is not active`).

---

#### 6.6. Cấp token hỗ trợ khẩn cấp (Support Access Impersonation)
- **API:** `POST /api/v1/platform/tenants/{tenantId}/support-access`
- **Headers:** `Authorization: Bearer <ADMIN_TOKEN>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/platform/tenants/<DÁN_TENANT_ID_A>/support-access `
    -H "Authorization: Bearer <DÁN_ADMIN_TOKEN>" `
    -H "Content-Type: application/json" `
    -d '{
      "durationMinutes": 60,
      "reason": "Hỗ trợ khách hàng khắc phục sự cố cấu hình thực đơn"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Cấp một token tạm thời có hiệu lực 60 phút, quyền hạn gán với gian hàng đó để nhân viên kỹ thuật vào hỗ trợ, toàn bộ hành động đều được ghi vào `platform_audit_logs`.

---

### Luồng 7: Vành đai An ninh Gateway, Rate Limiting & Thu hồi Token

#### 7.1. Truy vấn Public Key JWKS
- **API:** `GET /api/v1/auth/.well-known/jwks.json`
- **cURL:**
  ```powershell
  curl -i http://localhost:8080/api/v1/auth/.well-known/jwks.json
  ```
- **Kỳ vọng:** Trả về JSON Web Key Set chứa RSA Public Key 2048-bit (`alg: "RS256"`, `kid: "bf-auth-key-v1"`).

---

#### 7.2. Kiểm tra Correlation ID & Rate Limiting Headers
- **cURL:**
  ```powershell
  curl -i http://localhost:8080/api/v1/products/1
  ```
- **Kỳ vọng:** Headers trả về có đầy đủ:
  - `X-Request-Id`: UUID duy nhất của request phục vụ Distributed Tracing.
  - `X-RateLimit-Remaining`: Số lượt gọi còn lại trong bucket hiện tại.
  - `X-RateLimit-Replenish-Rate`: Tốc độ hồi token (10/s).
  - `X-RateLimit-Burst-Capacity`: Dung lượng tối đa (20).

---

#### 7.3. Kích hoạt phòng vệ HTTP 429 Too Many Requests (Token Bucket)
Gửi dồn dập vượt quá 20 request/giây vào Gateway:
```powershell
1..30 | ForEach-Object { curl -s -o /dev/null -w "%{http_code}`n" http://localhost:8080/api/v1/products/1 }
```
- **Kỳ vọng:** Các request vượt ngưỡng burst lập tức nhận mã `HTTP 429 Too Many Requests` kèm header `Retry-After: 1`.

---

#### 7.4. Kiểm thử Chống Giả Mạo Header (Sanitization & Internal Secret)
Thử gửi request từ ngoài Internet cố tình kèm header nội bộ giả mạo:
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/staffs `
    -H "Authorization: Bearer <DÁN_STAFF_TOKEN>" `
    -H "X-Internal-Secret: fake-secret-token" `
    -H "X-User-Role: OWNER" `
    -H "Content-Type: application/json" `
    -d '{"username": "hacker", "pin": "9999"}'
  ```
- **Kỳ vọng:** `JwtAuthGlobalFilter` tại Gateway sẽ **xóa sạch** các header `X-Internal-Secret` và `X-User-Role` do client tự gửi lên, chỉ tin tưởng thông tin giải mã từ Bearer token hợp lệ.

---

#### 7.5. Kiểm thử Chặn Tấn Công Path Traversal
- **cURL:**
  ```powershell
  curl -i http://localhost:8080/api/v1/products/../secret/passwords
  ```
- **Kỳ vọng:** `HTTP/1.1 400 Bad Request` do Gateway chặn đứng các ký tự nguy hiểm `..`.

---

#### 7.6. Đăng xuất và Thu hồi Token qua Danh sách đen Redis
- **API:** `POST /api/v1/auth/logout`
- **Headers:** `Authorization: Bearer <STAFF_TOKEN>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/logout `
    -H "Authorization: Bearer <DÁN_STAFF_TOKEN>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK` (`"Logged out successfully"`).
- **Kiểm tra Redis:** `docker exec -it bf-redis redis-cli KEYS blacklist:token:*` sẽ thấy JTI của token này được lưu với TTL bằng đúng thời hạn còn lại của JWT.
- **Xác minh chặn:** Dùng lại token này để gọi bất kỳ API nào qua Gateway:
  ```powershell
  curl -i -X GET http://localhost:8080/api/v1/categories `
    -H "Authorization: Bearer <DÁN_STAFF_TOKEN_ĐÃ_LOGOUT>"
  ```
  *Kết quả:* Gateway phát hiện token nằm trong blacklist và trả về ngay `HTTP/1.1 401 Unauthorized`!

---

## 🔬 5. Quy Trình Chạy Bộ Kiểm Thử Tự Động (Automated Testing with Gradle)

Hệ thống cho phép thực thi kiểm thử tự động độc lập từng phần hoặc toàn bộ mono-repo thông qua Gradle Wrapper:

```mermaid
flowchart LR
    subgraph Step1 [1. Shared Module]
        C[common-library:test]
    end
    subgraph Step2 [2. Core Services]
        A[auth-service:test]
        CAT[catalog-service:test]
        R[recipe-service:test]
    end
    subgraph Step3 [3. Contract Testing]
        CT[catalog-service:contractTest] --> STUB[publishToMavenLocal]
        STUB --> GW_TEST[api-gateway:test]
    end
    subgraph Step4 [4. Mono-repo Verification]
        ALL[gradlew test]
    end

    Step1 --> Step2 --> Step3 --> Step4
```

---

### 5.1. Chạy Unit Test & Slice Test từng Service

```powershell
# 1. Kiểm thử thư viện dùng chung (TenantContextHolder, ThreadLocal, Filters)
.\gradlew.bat :common-library:test

# 2. Kiểm thử Auth Service (JWT, PIN, JWKS, Multi-tenant Isolation, 2FA, Owner Auth)
.\gradlew.bat :auth-service:test

# 3. Kiểm thử Catalog Service (Thực đơn món ăn, Category, Options JSONB)
.\gradlew.bat :catalog-service:test

# 4. Kiểm thử Recipe Service (100 tests: E2E Integration, UoM Conversion Engine, BOM Deductions, Edge Cases)
.\gradlew.bat :recipe-service:test
```

---

### 5.2. Chạy Consumer-Driven Contract Testing

Quy trình xác thực hợp đồng API giữa `catalog-service` (Provider) và `api-gateway` / `recipe-service` (Consumers):

```powershell
# Bước 1: Sinh và chạy kiểm thử hợp đồng tại Provider (catalog-service)
.\gradlew.bat :catalog-service:contractTest

# Bước 2: Đóng gói và xuất bản WireMock Stub JAR lên kho Maven cục bộ (~/.m2)
.\gradlew.bat :catalog-service:verifierStubsJar :catalog-service:publishToMavenLocal

# Bước 3: Chạy Integration Test tại API Gateway (nạp Stub Runner kiểm thử định tuyến & filters)
.\gradlew.bat :api-gateway:test
```

> [!NOTE]
> File [`api-gateway/build.gradle`](../api-gateway/build.gradle) đã được cấu hình tự động: `tasks.named('test') { dependsOn ':catalog-service:publishToMavenLocal' }`. Do đó khi bạn chạy lệnh `:api-gateway:test`, Gradle sẽ tự động build và cập nhật stub của Catalog mới nhất.

---

### 5.3. Chạy toàn bộ Mono-repo Test Suite

Để đảm bảo toàn bộ mã nguồn không phát sinh lỗi hồi quy (regression) trước khi tạo Pull Request:

```powershell
.\gradlew.bat test
```

---

### 5.4. Xem báo cáo kiểm thử HTML Report

Sau khi chạy xong test, Gradle tự động tạo các báo cáo đồ họa trực quan tại:
- **Báo cáo tổng hợp Mono-repo:** `build/reports/tests/test/index.html`
- **Báo cáo từng service:** `<service-name>/build/reports/tests/test/index.html`
- **Báo cáo Contract Test:** `catalog-service/build/reports/tests/contractTest/index.html`

Mở báo cáo bằng trình duyệt để xem tỷ lệ pass/fail, thời gian thực thi của từng test case:
```powershell
Start-Process "build\reports\tests\test\index.html"
```

---

## ❓ 6. Bảng Mã Lỗi Phổ Biến & Hướng Dẫn Khắc Phục (Troubleshooting & FAQs)

| Mã lỗi HTTP | Nguyên nhân phổ biến | Cách khắc phục |
| :---: | :--- | :--- |
| **`400 Bad Request`** | Header `X-Tenant-Id` không đúng chuẩn UUID, hoặc body thiếu trường bắt buộc (`@Valid`). | Kiểm tra định dạng `X-Tenant-Id` phải là UUID (ví dụ `11111111-1111-1111-1111-111111111111`). Kiểm tra thông báo chi tiết trong payload `ApiResponse.error`. |
| **`401 Unauthorized`** | - Chưa đính kèm `Authorization: Bearer <token>`.<br>- Token đã hết hạn (`exp`) hoặc bị thu hồi (nằm trong Redis blacklist).<br>- Nhập sai username hoặc PIN (hoặc nhầm Header `X-Tenant-Id` của quán khác). | Đăng nhập lại để lấy token mới. Đảm bảo đúng Header `X-Tenant-Id` của quán tương ứng. |
| **`403 Forbidden`** | Người dùng không đủ quyền thực hiện hành vi (`@PreAuthorize`). Ví dụ nhân viên `CASHIER` cố tình gọi API tạo món ăn (`hasRole('OWNER')`). | Sử dụng token của tài khoản có vai trò phù hợp (`OWNER` hoặc `SUPER_ADMIN`). |
| **`404 Not Found`** | Gọi sai URL endpoint hoặc không tìm thấy Entity (`productId`, `tenantId`). | Kiểm tra lại đường dẫn API hoặc kiểm tra dữ liệu trong database qua Adminer (`http://localhost:8085`). |
| **`409 Conflict`** | Trùng lặp `tenantCode`, `email`, `phone`, trùng `username` trong cùng quán, hoặc trùng nguyên liệu trong công thức BOM. | Đổi giá trị dữ liệu đầu vào hoặc kiểm tra bản ghi đã tồn tại. |
| **`422 Unprocessable`** | Đơn vị đo lường trong công thức không tương thích với đơn vị lưu kho (ví dụ `g` sang `ml` mà không có `customFactor`). | Cung cấp đơn vị cùng nhóm đo lường hoặc bổ sung hệ số quy đổi `customFactor`. |
| **`429 Too Many Requests`** | Gửi request vượt quá giới hạn Token Bucket Rate Limiting của Gateway. | Chờ 1 giây theo header `Retry-After: 1` hoặc tăng ngưỡng `burst-capacity` trong file cấu hình Gateway. |
| **`503 Service Unavailable`** | Dịch vụ phụ thuộc (Catalog, Inventory) đang bị tắt hoặc không phản hồi. | Kiểm tra terminal của service phụ thuộc xem đã khởi động sẵn sàng chưa. |
| **Kết nối DB bị từ chối** | Container `bf-postgres` chưa khởi động hoặc chưa xong khởi tạo. | Chạy lệnh `docker compose -f infra/docker-compose.yml up -d` và chờ 5-10 giây để PostgreSQL sẵn sàng nhận kết nối. |
| **Lỗi Contract Stub** | Chạy test Gateway bị báo không tìm thấy stub `com.bf:catalog-service:+:stubs:8081`. | Chạy lệnh: `.\gradlew.bat :catalog-service:verifierStubsJar :catalog-service:publishToMavenLocal`. |

---

> [!TIP]
> **Tài liệu tham khảo chuyên sâu:**
> - Luồng Đa khách thuê & Log Hibernate: 👉 [**04-developer-guides/manual-testing-guide.md**](04-developer-guides/manual-testing-guide.md)
> - Luồng Contract Testing chi tiết: 👉 [**04-developer-guides/contract-testing-guide.md**](04-developer-guides/contract-testing-guide.md)
> - Hướng dẫn vận hành hạ tầng Docker: 👉 [**RUN_GUIDE.md**](RUN_GUIDE.md)
```powershell
# 1. Kiểm tra API Gateway gom Swagger
curl -i http://localhost:8080/v3/api-docs/auth-service

# 2. Kiểm tra JWKS Public Key từ Auth Service
curl -i http://localhost:8083/.well-known/jwks.json

# 3. Kiểm tra Catalog Service
curl -i http://localhost:8081/v3/api-docs

# 4. Kiểm tra Recipe Service
curl -i http://localhost:8084/v3/api-docs
```

Nếu tất cả các lệnh trên trả về `HTTP/1.1 200 OK` kèm nội dung JSON hợp lệ, hệ thống backend đã sẵn sàng 100% để thực hiện kiểm thử!

---

## 🛠️ 3. Hệ Sinh Thái Công Cụ Kiểm Thử & Hướng Dẫn Sử Dụng

### 3.1. Central Swagger UI (API Gateway - Port 8080)

- **Địa chỉ:** [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html)
- **Cách dùng:** 
  1. Mở menu thả xuống **Select a definition** ở góc trên cùng bên phải màn hình.
  2. Chọn service cần kiểm thử:
     - `Auth Service`: Đăng ký, đăng nhập chủ quán, PIN nhân viên, khôi phục mật khẩu, Super Admin 2FA.
     - `Catalog Service`: Quản lý danh mục và thực đơn món ăn.
     - `Recipe Service`: Công thức định lượng nguyên liệu BOM, tính toán trừ kho dự kiến.
  3. Mọi request gửi đi từ giao diện này đều tự động đi qua Gateway (cổng `8080`), được kiểm tra Rate Limiting và gắn header bảo vệ nội bộ.
  4. Để test các API cần xác thực: Nhấn nút **Authorize** 🔓 ở đầu nhóm endpoint, nhập: `Bearer <access_token>` và nhấn **Authorize**.

---

### 3.2. Direct Swagger UI (Từng Microservice)

Dành cho kiểm thử trực tiếp tính năng của từng service mà không muốn qua Gateway:
- **Auth Service:** [http://localhost:8083/swagger-ui.html](http://localhost:8083/swagger-ui.html)
- **Catalog Service:** [http://localhost:8081/swagger-ui.html](http://localhost:8081/swagger-ui.html)
- **Recipe Service:** [http://localhost:8084/swagger-ui.html](http://localhost:8084/swagger-ui.html)

---

### 3.3. Adminer Web UI (PostgreSQL GUI - Port 8085)

- **Địa chỉ:** [http://localhost:8085](http://localhost:8085)
- **Thông số đăng nhập:**
  - **Hệ thống (System):** `PostgreSQL`
  - **Máy chủ (Server):** `bf-postgres` (hoặc `localhost` nếu dùng DBeaver / DataGrip)
  - **Tài khoản / Mật khẩu:** `postgres` / `secretpassword`
  - **Cơ sở dữ liệu (Database):** Nhập tên database cần xem: `auth_db`, `catalog_db`, `recipe_db`, hoặc `order_db`.
- **Ứng dụng kiểm thử:**
  - Xác nhận bản ghi sau khi gọi API tạo dữ liệu.
  - Kiểm tra trường `tenant_id` có được `TenantEntityListener` tự động gán chuẩn xác hay không.
  - Xem cột `password_hash` xem đã được BCrypt băm hay chưa.
  - Kiểm tra bảng `platform_audit_logs` sau các thao tác quản trị Super Admin.

---

### 3.4. RabbitMQ Management Dashboard (Port 15672)

- **Địa chỉ:** [http://localhost:15672](http://localhost:15672)
- **Tài khoản:** `guest` | **Mật khẩu:** `guest`
- **Ứng dụng kiểm thử:** Giám sát các Queue và Exchange phát sinh sự kiện liên service (như `order-created`, `bom-deduction`).

---

### 3.5. Redis CLI (Giám sát Blacklist & Rate Limit)

Sử dụng terminal để truy cập trực tiếp vào container Redis:

```powershell
docker exec -it bf-redis redis-cli
```

Các lệnh hữu ích khi kiểm thử:
```redis
# 1. Xem tất cả các key đang lưu trong Redis
KEYS *

# 2. Kiểm tra token đã bị đưa vào Blacklist sau khi gọi logout chưa
KEYS blacklist:token:*

# 3. Xem thời gian sống còn lại của token bị thu hồi (TTL theo giây)
TTL blacklist:token:<jti-uuid>

# 4. Kiểm tra số token bucket còn lại của rate limiter theo IP client
KEYS request_rate_limiter.*
```

---

### 3.6. cURL & REST Clients (Postman / Bruno / VS Code Thunder Client)

Khi kiểm thử qua cURL hoặc các công cụ như Postman, hãy cấu hình các biến môi trường:
- `BASE_URL`: `http://localhost:8080` (hoặc port trực tiếp của service).
- `TOKEN`: Chuỗi access token RSA-256 JWT nhận được sau khi đăng nhập.
- `TENANT_ID`: UUID của gian hàng hiện tại.

Quy chuẩn Header bắt buộc:
```http
Authorization: Bearer {{TOKEN}}
X-Tenant-Id: {{TENANT_ID}}
Content-Type: application/json
```

---

### 3.7. Bộ kiểm thử tự động Gradle

- Tích hợp sẵn JUnit 5, Mockito, AssertJ, Spring Cloud Contract.
- Hỗ trợ chạy từng tầng test độc lập hoặc chạy toàn bộ dự án từ dòng lệnh (xem chi tiết tại [Mục 5](#-5-quy-trình-chạy-bộ-kiểm-thử-tự-động-automated-testing-with-gradle)).

---

## 📋 4. Kịch Bản Kiểm Thử Chi Tiết TẤT CẢ Các Luồng Nghiệp Vụ

---

### Luồng 1: Đăng ký Gian hàng & Định danh Cửa hàng (US-01, US-03)

#### Bối cảnh:
Mô phỏng quy trình một khách hàng mới đăng ký tài khoản chủ quán SaaS (Bước 1), khởi tạo gian hàng đầu tiên (Bước 2), mở thêm chi nhánh thứ hai (Multi-Store), và thiết bị bán hàng POS tại quầy thực hiện định danh cửa hàng qua mã code.

```mermaid
sequenceDiagram
    autonumber
    actor Owner as Chủ Quán (Frontend)
    participant GW as api-gateway :8080
    participant Auth as auth-service :8083
    participant DB as PostgreSQL (auth_db)

    Note over Owner, DB: BƯỚC 1: ĐĂNG KÝ TÀI KHOẢN CÁ NHÂN
    Owner ->> GW: POST /api/v1/auth/registration/account\n{email, phone, fullName}
    GW ->> Auth: Forward request
    Auth ->> DB: INSERT users (status='PENDING_STORE')
    Auth -->> Owner: 201 Created (userId: ownerId)

    Note over Owner, DB: BƯỚC 2: KHỞI TẠO CỬA HÀNG ĐẦU TIÊN
    Owner ->> GW: POST /api/v1/auth/registration/store\n{ownerId, tenantCode: 'trasuatac', password}
    GW ->> Auth: Forward request
    Auth ->> DB: INSERT tenants (tenant_code='trasuatac')
    Auth ->> DB: UPDATE users (tenant_id=tenantId, status='ACTIVE', role='OWNER')
    Auth -->> Owner: 201 Created (tenantId, status: 'ACTIVE')

    Note over Owner, DB: BƯỚC 3: MÁY POS ĐỊNH DANH CỬA HÀNG (RESOLVE)
    Owner ->> GW: POST /api/v1/auth/tenants/resolve\n{tenantCode: 'trasuatac'}
    GW ->> Auth: Forward request
    Auth ->> DB: SELECT tenant WHERE tenant_code='trasuatac' AND status='ACTIVE'
    Auth -->> Owner: 200 OK (tenantId, tenantCode, tenantName)
```

---

#### 1.1. Đăng ký tài khoản chủ quán
- **API:** `POST /api/v1/auth/registration/account`
- **Swagger:** `Auth Service` > `Tenant Registration` > `POST /api/v1/auth/registration/account`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/registration/account `
    -H "Content-Type: application/json" `
    -d '{
      "email": "chuanquana@gmail.com",
      "phone": "0901111111",
      "fullName": "Nguyễn Văn Chủ Quán A"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created`. Response chứa:
  ```json
  {
    "status": 201,
    "message": "Owner account created successfully. Please set up your store.",
    "data": {
      "userId": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
      "email": "chuanquana@gmail.com",
      "phone": "0901111111",
      "fullName": "Nguyễn Văn Chủ Quán A",
      "status": "PENDING_STORE"
    }
  }
  ```
  *(Lưu lại giá trị `userId` này thành `OWNER_ID_A`)*.

---

#### 1.2. Khởi tạo gian hàng & mật khẩu chủ quán
- **API:** `POST /api/v1/auth/registration/store`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/registration/store `
    -H "Content-Type: application/json" `
    -d '{
      "ownerId": "<DÁN_OWNER_ID_A>",
      "tenantCode": "trasuatac",
      "tenantName": "Trà Sữa Tắc Cơ Sở 1",
      "password": "Password123"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created`. Response chứa:
  ```json
  {
    "status": 201,
    "message": "Store registered successfully. Your account is now active.",
    "data": {
      "tenantId": "11111111-1111-1111-1111-111111111111",
      "tenantCode": "trasuatac",
      "tenantName": "Trà Sữa Tắc Cơ Sở 1",
      "status": "ACTIVE"
    }
  }
  ```
  *(Lưu lại giá trị `tenantId` này thành `TENANT_ID_A`)*.

---

#### 1.3. Mở thêm chi nhánh 2 cho cùng chủ quán (Multi-Store)
- **API:** `POST /api/v1/auth/registration/store`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/registration/store `
    -H "Content-Type: application/json" `
    -d '{
      "ownerId": "<DÁN_OWNER_ID_A>",
      "tenantCode": "trasuatac-cn2",
      "tenantName": "Trà Sữa Tắc - Chi Nhánh 2",
      "password": "Password123"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created`. Tạo thành công gian hàng thứ hai gắn với cùng một `owner_id`.

---

#### 1.4. Tra cứu & Định danh cửa hàng trên thiết bị POS/KDS (Tenant Resolution)
- **API:** `POST /api/v1/auth/tenants/resolve`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/tenants/resolve `
    -H "Content-Type: application/json" `
    -d '{
      "tenantCode": "trasuatac"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về `tenantId` và `tenantName` để máy POS lưu vào LocalStorage phục vụ các bước đăng nhập ca làm việc tiếp theo.

---

### Luồng 2: Xác thực Chủ quán, Đổi gian hàng & Khôi phục mật khẩu (US-20)

#### 2.1. Đăng nhập chủ quán trên Web Admin
- **API:** `POST /api/v1/auth/login`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/login `
    -H "Content-Type: application/json" `
    -d '{
      "email": "chuanquana@gmail.com",
      "password": "Password123"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`.
  - Trả về `accessToken` RSA-256 JWT, `tenantId` đang kích hoạt mặc định.
  - Danh sách `stores` chứa tất cả các chi nhánh mà chủ quán này đang sở hữu.
  *(Lưu `accessToken` này thành `OWNER_TOKEN`)*.

---

#### 2.2. Chuyển đổi ngữ cảnh gian hàng làm việc (Switch Tenant)
- **API:** `POST /api/v1/auth/switch-tenant`
- **Headers:** `Authorization: Bearer <OWNER_TOKEN>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/switch-tenant `
    -H "Authorization: Bearer <DÁN_OWNER_TOKEN>" `
    -H "Content-Type: application/json" `
    -d '{
      "targetTenantId": "<DÁN_TENANT_ID_CHI_NHÁNH_2>"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Cấp mới một JWT mang claim `tenant_id` là chi nhánh 2, giúp chủ quán chuyển bàn làm việc tức thì mà không cần nhập lại mật khẩu.

---

#### 2.3. Yêu cầu khôi phục mật khẩu (Forgot Password - Chống dò quét Anti-Enumeration)
- **API:** `POST /api/v1/auth/forgot-password`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/forgot-password `
    -H "Content-Type: application/json" `
    -d '{
      "email": "chuanquana@gmail.com"
    }'
  ```
- **Kỳ vọng:** Luôn trả về `HTTP/1.1 200 OK` với thông báo trung tính kể cả khi email không tồn tại trong hệ thống (bảo mật tuyệt đối chống dò quét tài khoản).
- **Kiểm tra Token sinh ra:** Mở Adminer (`http://localhost:8085` > `auth_db` > bảng `password_reset_tokens`) để lấy chuỗi `token` vừa sinh.

---

#### 2.4. Kiểm tra tính hợp lệ của Token đặt lại mật khẩu
- **API:** `GET /api/v1/auth/reset-password/validate?token=<TOKEN_RESET>`
- **cURL:**
  ```powershell
  curl -i -X GET "http://localhost:8080/api/v1/auth/reset-password/validate?token=<TOKEN_TRONG_DB>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK` kèm `valid: true`.

---

#### 2.5. Đặt lại mật khẩu mới
- **API:** `POST /api/v1/auth/reset-password`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/reset-password `
    -H "Content-Type: application/json" `
    -d '{
      "token": "<TOKEN_TRONG_DB>",
      "newPassword": "NewPassword@2026"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Mật khẩu được cập nhật hash mới. Toàn bộ các phiên đăng nhập cũ trên mọi thiết bị lập tức bị vô hiệu hóa.

---

#### 2.6. Kiểm thử khóa tài khoản khi nhập sai quá 5 lần (Brute-force Lockout)
1. Gửi request `POST /api/v1/auth/login` với mật khẩu sai liên tục 5 lần.
2. Tại lần thứ 6: Hệ thống trả về `HTTP/1.1 401 Unauthorized` kèm thông báo tài khoản bị tạm khóa trong 15 phút (`Account is temporarily locked due to too many failed attempts`).

---

### Luồng 3: Quản lý Nhân viên & Đăng nhập PIN Đa khách thuê (US-02)

#### Bối cảnh:
Mô phỏng 2 gian hàng cạnh tranh:
- **Quán A:** Trà Sữa Tắc (`TENANT_ID_A`)
- **Quán B:** Phở Gia Truyền (`TENANT_ID_B`)
Xác minh 3 nguyên tắc: Nhân viên đăng nhập bằng mã PIN 4 số; Cô lập Namespace (cùng username `thuong`); Ngăn chặn triệt để hành vi truy cập chéo giữa 2 quán.

```mermaid
sequenceDiagram
    autonumber
    actor QA as Tester (cURL / Swagger)
    participant Auth as auth-service :8083
    participant DB as PostgreSQL (auth_db)

    Note over QA, DB: 1. Tạo nhân viên "thuong" Quán A (PIN: 1234)
    QA ->> Auth: POST /api/v1/auth/staffs\nX-Tenant-Id: TENANT_A\nBody: {username: "thuong", pin: "1234", role: "CASHIER"}
    Auth ->> DB: INSERT users (tenant_id = TENANT_A, username = 'thuong')
    Auth -->> QA: 201 Created

    Note over QA, DB: 2. Tạo nhân viên "thuong" Quán B (PIN: 5678)
    QA ->> Auth: POST /api/v1/auth/staffs\nX-Tenant-Id: TENANT_B\nBody: {username: "thuong", pin: "5678", role: "CASHIER"}
    Auth ->> DB: INSERT users (tenant_id = TENANT_B, username = 'thuong')
    Auth -->> QA: 201 Created (Namespace cô lập thành công!)

    Note over QA, DB: 3. Đăng nhập đúng Quán A
    QA ->> Auth: POST /api/v1/auth/staffs/login\nX-Tenant-Id: TENANT_A\nBody: {username: "thuong", pin: "1234"}
    Auth -->> QA: 200 OK + JWT Token

    Note over QA, DB: 4. Tấn công truy cập chéo: Dùng PIN Quán A vào Header Quán B
    QA ->> Auth: POST /api/v1/auth/staffs/login\nX-Tenant-Id: TENANT_B\nBody: {username: "thuong", pin: "1234"}
    Auth ->> DB: Query WHERE tenant_id = TENANT_B AND username = 'thuong'
    Auth -->> QA: 401 Unauthorized ("Invalid username or PIN")
```

---

#### 3.1. Tạo nhân viên thu ngân `thuong` tại Quán A
- **API:** `POST /api/v1/auth/staffs`
- **Headers:** `Authorization: Bearer <OWNER_TOKEN>`, `X-Tenant-Id: <TENANT_ID_A>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/staffs `
    -H "Authorization: Bearer <DÁN_OWNER_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>" `
    -H "Content-Type: application/json" `
    -d '{
      "username": "thuong",
      "pin": "1234",
      "fullName": "Nguyễn Thị Thương - Quán A",
      "role": "CASHIER"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created`. Nhân viên được tạo với `roleCode: "CASHIER"`.

---

#### 3.2. Kiểm thử cô lập Namespace: Tạo cùng username `thuong` cho Quán B
*(Giả sử bạn đã khởi tạo thêm Quán B có mã `TENANT_ID_B`)*
- **API:** `POST /api/v1/auth/staffs`
- **Headers:** `Authorization: Bearer <OWNER_TOKEN_B>`, `X-Tenant-Id: <TENANT_ID_B>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/staffs `
    -H "Authorization: Bearer <DÁN_OWNER_TOKEN_B>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_B>" `
    -H "Content-Type: application/json" `
    -d '{
      "username": "thuong",
      "pin": "5678",
      "fullName": "Trần Văn Thương - Quán B",
      "role": "CASHIER"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created` thành công! Không xảy ra lỗi trùng lặp `409 Conflict` vì Unique Index được đánh theo cặp `(tenant_id, LOWER(username))`.

---

#### 3.3. Đăng nhập nhân viên ca làm việc Quán A
- **API:** `POST /api/v1/auth/staffs/login`
- **Headers:** `X-Tenant-Id: <TENANT_ID_A>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/staffs/login `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>" `
    -H "Content-Type: application/json" `
    -d '{
      "username": "thuong",
      "pin": "1234"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về `accessToken` RSA-256 chứa claim `role: "CASHIER"`, `tenant_id: "<TENANT_ID_A>"`.
  *(Lưu token này thành `STAFF_TOKEN`)*.

---

#### 3.4. Kiểm thử Chặn Truy Cập Chéo (Cross-tenant Data Isolation)
Gửi username và mã PIN của Quán A (`1234`), nhưng cố tình gắn Header `X-Tenant-Id` của Quán B (`TENANT_ID_B`):
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/staffs/login `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_B>" `
    -H "Content-Type: application/json" `
    -d '{
      "username": "thuong",
      "pin": "1234"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 401 Unauthorized` (`"Invalid username or PIN"`).
- **Phân tích cơ chế:** `TenantFilterAspect` kích hoạt Hibernate Filter `WHERE tenant_id = TENANT_ID_B`. Tại Quán B, PIN của `thuong` là `5678`, do đó câu lệnh SQL hoàn toàn không khớp bản ghi Quán A. Hành vi xâm nhập chéo bị chặn 100%!

---

#### 3.5. Kiểm thử định dạng Tenant Header không hợp lệ
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/staffs/login `
    -H "X-Tenant-Id: ma-quan-khong-phai-uuid" `
    -H "Content-Type: application/json" `
    -d '{"username": "thuong", "pin": "1234"}'
  ```
- **Kỳ vọng:** `HTTP/1.1 400 Bad Request` kèm thông báo: `"Invalid X-Tenant-Id format. Must be a valid UUID."`.

---

### Luồng 4: Quản trị Thực đơn & Danh mục món ăn (US-05)

#### 4.1. Tạo mới danh mục món ăn
- **API:** `POST /api/v1/categories`
- **Headers:** `Authorization: Bearer <OWNER_TOKEN>`, `X-Tenant-Id: <TENANT_ID_A>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/categories `
    -H "Authorization: Bearer <DÁN_OWNER_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>" `
    -H "Content-Type: application/json" `
    -d '{
      "categoryCode": "DM-TRASUA",
      "categoryName": "Trà Sữa Tươi",
      "description": "Các món trà sữa pha chế từ lá trà nguyên chất",
      "displayOrder": 1
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created`. Nhận về `id` của danh mục (`CATEGORY_ID`).

---

#### 4.2. Lấy danh sách danh mục của quán
- **API:** `GET /api/v1/categories`
- **Headers:** `Authorization: Bearer <STAFF_TOKEN>`, `X-Tenant-Id: <TENANT_ID_A>`
- **cURL:**
  ```powershell
  curl -i -X GET http://localhost:8080/api/v1/categories `
    -H "Authorization: Bearer <DÁN_STAFF_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về mảng danh mục được sắp xếp theo `displayOrder`.

---

#### 4.3. Tạo món ăn mới kèm cấu hình JSONB Options (Size, Topping, Đường, Đá)
- **API:** `POST /api/v1/products`
- **Headers:** `Authorization: Bearer <OWNER_TOKEN>`, `X-Tenant-Id: <TENANT_ID_A>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/products `
    -H "Authorization: Bearer <DÁN_OWNER_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>" `
    -H "Content-Type: application/json" `
    -d '{
      "categoryId": "<DÁN_CATEGORY_ID>",
      "productCode": "SP-TRASUATAC",
      "productName": "Trà Sữa Tắc Đặc Biệt",
      "price": 35000.0,
      "unit": "Ly",
      "imageUrl": "https://cdn.example.com/trasuatac.jpg",
      "isTopping": false,
      "optionsConfig": {
        "sizes": [
          {"code": "M", "name": "Size Vừa", "priceAdjustment": 0},
          {"code": "L", "name": "Size Lớn", "priceAdjustment": 6000}
        ],
        "sugarLevels": [0, 30, 50, 70, 100],
        "iceLevels": [0, 50, 100]
      }
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 201 Created`. Nhận về `id` của món ăn (`PRODUCT_ID`).

---

#### 4.4. Tra cứu chi tiết món ăn theo ID
- **API:** `GET /api/v1/products/{id}`
- **cURL:**
  ```powershell
  curl -i -X GET http://localhost:8080/api/v1/products/<DÁN_PRODUCT_ID> `
    -H "Authorization: Bearer <STAFF_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về đầy đủ thông tin món ăn và optionsConfig dạng JSONB.

---

#### 4.5. Đổi trạng thái kinh doanh của món ăn (Tạm hết hàng)
- **API:** `PATCH /api/v1/products/{id}/status`
- **cURL:**
  ```powershell
  curl -i -X PATCH http://localhost:8080/api/v1/products/<DÁN_PRODUCT_ID>/status `
    -H "Authorization: Bearer <OWNER_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>" `
    -H "Content-Type: application/json" `
    -d '{
      "status": "OUT_OF_STOCK"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trạng thái chuyển thành `OUT_OF_STOCK`, máy POS lập tức ẩn hoặc làm mờ món ăn này.

---

### Luồng 5: Định lượng Món ăn BOM & Khấu trừ kho dự kiến (Recipe Management)

#### Bối cảnh:
Mô hình **Two-Phase Atomic Execution Pattern** tại `recipe-service`: 
- Kiểm tra món ăn tại `catalog-service`
- Tra cứu đơn vị lưu kho nguyên liệu tại `inventory-service`
- Tự động quy đổi đơn vị pha chế sang đơn vị lưu kho qua `DefaultUnitConversionEngine`
- Lưu trữ công thức nguyên tử và tính toán khấu trừ kho khi bán $N$ phần ăn.

---

#### 5.1. Thiết lập bảng định lượng công thức món ăn (BOM)
- **API:** `POST /api/v1/recipes/products/{productId}`
- **Headers:** `Authorization: Bearer <OWNER_TOKEN>`, `X-Tenant-Id: <TENANT_ID_A>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/recipes/products/<DÁN_PRODUCT_ID> `
    -H "Authorization: Bearer <DÁN_OWNER_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>" `
    -H "Content-Type: application/json" `
    -d '{
      "items": [
        {
          "rawMaterialId": "e00a119b-acae-4928-ba3a-6b84c1189f01",
          "quantity": 30.0,
          "unit": "g",
          "customFactor": null
        },
        {
          "rawMaterialId": "e00a119b-acae-4928-ba3a-6b84c1189f02",
          "quantity": 150.0,
          "unit": "ml",
          "customFactor": null
        }
      ]
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về `RecipeDetailDto` chứa danh sách nguyên liệu, hệ số quy đổi `conversionFactor`, và lượng tương đương lưu kho `stockEquivalentQuantity` (Ví dụ: `30g` quy đổi sang `0.03 kg`).

---

#### 5.2. Tra cứu chi tiết công thức định lượng
- **API:** `GET /api/v1/recipes/products/{productId}`
- **cURL:**
  ```powershell
  curl -i -X GET http://localhost:8080/api/v1/recipes/products/<DÁN_PRODUCT_ID> `
    -H "Authorization: Bearer <STAFF_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về chi tiết công thức để đầu bếp hoặc quầy pha chế tham khảo.

---

#### 5.3. Tính toán dự toán trừ kho khi bán N phần món ăn (Deduction Preview)
- **API:** `GET /api/v1/recipes/products/{productId}/deductions?quantity=3`
- **cURL:**
  ```powershell
  curl -i -X GET "http://localhost:8080/api/v1/recipes/products/<DÁN_PRODUCT_ID>/deductions?quantity=3" `
    -H "Authorization: Bearer <STAFF_TOKEN>" `
    -H "X-Tenant-Id: <DÁN_TENANT_ID_A>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về mảng các nguyên liệu cần trừ trong kho tương ứng cho 3 ly:
  - Cốt trà: $30\text{g} \times 3 = 90\text{g} = 0.09\text{ kg}$.
  - Sữa tươi: $150\text{ml} \times 3 = 450\text{ml} = 0.45\text{ lít}$.

---

#### 5.4. Kiểm thử lỗi lệch nhóm đơn vị đo (Incompatible UoM)
Gửi công thức yêu cầu nguyên liệu đường lưu kho theo `kg` nhưng định lượng theo đơn vị thể tích `ml` (không thể tự quy đổi nếu không có mật độ):
- **cURL:** Gửi body chứa `unit: "ml"` cho nguyên liệu có `stockUnit: "kg"`.
- **Kỳ vọng:** `HTTP/1.1 422 Unprocessable Entity` (`IncompatibleUnitException`).

---

#### 5.5. Kiểm thử lỗi trùng lặp nguyên liệu trong cùng công thức
Gửi danh sách `items` chứa 2 phần tử có cùng một `rawMaterialId`:
- **Kỳ vọng:** `HTTP/1.1 409 Conflict` (`DuplicateRecipeItemException`).

---

### Luồng 6: Quản trị Nền tảng & Xác thực 2 bước 2FA (Platform Super Admin - US-58)

#### Bối cảnh:
Dành riêng cho Quản trị viên hệ thống SaaS (`SUPER_ADMIN`). Bắt buộc qua 2 bước xác thực (Mật khẩu + mã TOTP 6 số từ Google Authenticator). Hỗ trợ khóa/mở khóa gian hàng và cấp quyền ủy quyền hỗ trợ khẩn cấp (Support Access Impersonation).

---

#### 6.1. Đăng nhập Super Admin Chặng 1
- **API:** `POST /api/v1/platform/auth/login`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/platform/auth/login `
    -H "Content-Type: application/json" `
    -d '{
      "usernameOrEmail": "admin@platform.com",
      "password": "AdminPassword123"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về `tempToken` và `require2Fa: true`.

---

#### 6.2. Thiết lập 2FA Authenticator (Setup 2FA)
*(Nếu tài khoản admin chưa kích hoạt 2FA)*
- **API:** `POST /api/v1/platform/auth/2fa/setup`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/platform/auth/2fa/setup `
    -H "Content-Type: application/json" `
    -d '{
      "tempToken": "<DÁN_TEMP_TOKEN>"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về `secret` (Base32) và `qrCodeUri` (để quét vào app Google Authenticator).

---

#### 6.3. Xác thực mã 2FA Chặng 2 (Verify TOTP Code)
- **API:** `POST /api/v1/platform/auth/verify-2fa`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/platform/auth/verify-2fa `
    -H "Content-Type: application/json" `
    -d '{
      "tempToken": "<DÁN_TEMP_TOKEN>",
      "totpCode": "123456"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Cấp phát `accessToken` RSA-256 chính thức có `role: "SUPER_ADMIN"`.
  *(Lưu token này thành `ADMIN_TOKEN`)*.

---

#### 6.4. Tra cứu danh sách và chỉ số gian hàng toàn hệ thống
- **API:** `GET /api/v1/platform/tenants/metrics`
- **Headers:** `Authorization: Bearer <ADMIN_TOKEN>`
- **cURL:**
  ```powershell
  curl -i -X GET http://localhost:8080/api/v1/platform/tenants/metrics `
    -H "Authorization: Bearer <DÁN_ADMIN_TOKEN>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Trả về tổng số gian hàng `totalTenants`, số lượng `activeTenants`, `suspendedTenants`.

---

#### 6.5. Khóa gian hàng khẩn cấp (Lock Tenant)
- **API:** `PUT /api/v1/platform/tenants/{tenantId}/status`
- **Headers:** `Authorization: Bearer <ADMIN_TOKEN>`
- **cURL:**
  ```powershell
  curl -i -X PUT http://localhost:8080/api/v1/platform/tenants/<DÁN_TENANT_ID_A>/status `
    -H "Authorization: Bearer <DÁN_ADMIN_TOKEN>" `
    -H "Content-Type: application/json" `
    -d '{
      "status": "SUSPENDED",
      "reason": "Vi phạm chính sách thanh toán phí nền tảng"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Gian hàng bị chuyển trạng thái `SUSPENDED`. Ngay sau đó, nếu nhân viên Quán A gọi login sẽ bị chặn ngay lập tức (`Store is not active`).

---

#### 6.6. Cấp token hỗ trợ khẩn cấp (Support Access Impersonation)
- **API:** `POST /api/v1/platform/tenants/{tenantId}/support-access`
- **Headers:** `Authorization: Bearer <ADMIN_TOKEN>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/platform/tenants/<DÁN_TENANT_ID_A>/support-access `
    -H "Authorization: Bearer <DÁN_ADMIN_TOKEN>" `
    -H "Content-Type: application/json" `
    -d '{
      "durationMinutes": 60,
      "reason": "Hỗ trợ khách hàng khắc phục sự cố cấu hình thực đơn"
    }'
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK`. Cấp một token tạm thời có hiệu lực 60 phút, quyền hạn gán với gian hàng đó để nhân viên kỹ thuật vào hỗ trợ, toàn bộ hành động đều được ghi vào `platform_audit_logs`.

---

### Luồng 7: Vành đai An ninh Gateway, Rate Limiting & Thu hồi Token

#### 7.1. Truy vấn Public Key JWKS
- **API:** `GET /api/v1/auth/.well-known/jwks.json`
- **cURL:**
  ```powershell
  curl -i http://localhost:8080/api/v1/auth/.well-known/jwks.json
  ```
- **Kỳ vọng:** Trả về JSON Web Key Set chứa RSA Public Key 2048-bit (`alg: "RS256"`, `kid: "bf-auth-key-v1"`).

---

#### 7.2. Kiểm tra Correlation ID & Rate Limiting Headers
- **cURL:**
  ```powershell
  curl -i http://localhost:8080/api/v1/products/1
  ```
- **Kỳ vọng:** Headers trả về có đầy đủ:
  - `X-Request-Id`: UUID duy nhất của request phục vụ Distributed Tracing.
  - `X-RateLimit-Remaining`: Số lượt gọi còn lại trong bucket hiện tại.
  - `X-RateLimit-Replenish-Rate`: Tốc độ hồi token (10/s).
  - `X-RateLimit-Burst-Capacity`: Dung lượng tối đa (20).

---

#### 7.3. Kích hoạt phòng vệ HTTP 429 Too Many Requests (Token Bucket)
Gửi dồn dập vượt quá 20 request/giây vào Gateway:
```powershell
1..30 | ForEach-Object { curl -s -o /dev/null -w "%{http_code}`n" http://localhost:8080/api/v1/products/1 }
```
- **Kỳ vọng:** Các request vượt ngưỡng burst lập tức nhận mã `HTTP 429 Too Many Requests` kèm header `Retry-After: 1`.

---

#### 7.4. Kiểm thử Chống Giả Mạo Header (Sanitization & Internal Secret)
Thử gửi request từ ngoài Internet cố tình kèm header nội bộ giả mạo:
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/staffs `
    -H "Authorization: Bearer <DÁN_STAFF_TOKEN>" `
    -H "X-Internal-Secret: fake-secret-token" `
    -H "X-User-Role: OWNER" `
    -H "Content-Type: application/json" `
    -d '{"username": "hacker", "pin": "9999"}'
  ```
- **Kỳ vọng:** `JwtAuthGlobalFilter` tại Gateway sẽ **xóa sạch** các header `X-Internal-Secret` và `X-User-Role` do client tự gửi lên, chỉ tin tưởng thông tin giải mã từ Bearer token hợp lệ.

---

#### 7.5. Kiểm thử Chặn Tấn Công Path Traversal
- **cURL:**
  ```powershell
  curl -i http://localhost:8080/api/v1/products/../secret/passwords
  ```
- **Kỳ vọng:** `HTTP/1.1 400 Bad Request` do Gateway chặn đứng các ký tự nguy hiểm `..`.

---

#### 7.6. Đăng xuất và Thu hồi Token qua Danh sách đen Redis
- **API:** `POST /api/v1/auth/logout`
- **Headers:** `Authorization: Bearer <STAFF_TOKEN>`
- **cURL:**
  ```powershell
  curl -i -X POST http://localhost:8080/api/v1/auth/logout `
    -H "Authorization: Bearer <DÁN_STAFF_TOKEN>"
  ```
- **Kỳ vọng:** `HTTP/1.1 200 OK` (`"Logged out successfully"`).
- **Kiểm tra Redis:** `docker exec -it bf-redis redis-cli KEYS blacklist:token:*` sẽ thấy JTI của token này được lưu với TTL bằng đúng thời hạn còn lại của JWT.
- **Xác minh chặn:** Dùng lại token này để gọi bất kỳ API nào qua Gateway:
  ```powershell
  curl -i -X GET http://localhost:8080/api/v1/categories `
    -H "Authorization: Bearer <DÁN_STAFF_TOKEN_ĐÃ_LOGOUT>"
  ```
  *Kết quả:* Gateway phát hiện token nằm trong blacklist và trả về ngay `HTTP/1.1 401 Unauthorized`!

---

## 🔬 5. Quy Trình Chạy Bộ Kiểm Thử Tự Động (Automated Testing with Gradle)

Hệ thống cho phép thực thi kiểm thử tự động độc lập từng phần hoặc toàn bộ mono-repo thông qua Gradle Wrapper:

```mermaid
flowchart LR
    subgraph Step1 [1. Shared Module]
        C[common-library:test]
    end
    subgraph Step2 [2. Core Services]
        A[auth-service:test]
        CAT[catalog-service:test]
        R[recipe-service:test]
    end
    subgraph Step3 [3. Contract Testing]
        CT[catalog-service:contractTest] --> STUB[publishToMavenLocal]
        STUB --> GW_TEST[api-gateway:test]
    end
    subgraph Step4 [4. Mono-repo Verification]
        ALL[gradlew test]
    end

    Step1 --> Step2 --> Step3 --> Step4
```

---

### 5.1. Chạy Unit Test & Slice Test từng Service

```powershell
# 1. Kiểm thử thư viện dùng chung (TenantContextHolder, ThreadLocal, Filters)
.\gradlew.bat :common-library:test

# 2. Kiểm thử Auth Service (JWT, PIN, JWKS, Multi-tenant Isolation, 2FA, Owner Auth)
.\gradlew.bat :auth-service:test

# 3. Kiểm thử Catalog Service (Thực đơn món ăn, Category, Options JSONB)
.\gradlew.bat :catalog-service:test

# 4. Kiểm thử Recipe Service (100 tests: E2E Integration, UoM Conversion Engine, BOM Deductions, Edge Cases)
.\gradlew.bat :recipe-service:test
```

---

### 5.2. Chạy Consumer-Driven Contract Testing

Quy trình xác thực hợp đồng API giữa `catalog-service` (Provider) và `api-gateway` / `recipe-service` (Consumers):

```powershell
# Bước 1: Sinh và chạy kiểm thử hợp đồng tại Provider (catalog-service)
.\gradlew.bat :catalog-service:contractTest

# Bước 2: Đóng gói và xuất bản WireMock Stub JAR lên kho Maven cục bộ (~/.m2)
.\gradlew.bat :catalog-service:verifierStubsJar :catalog-service:publishToMavenLocal

# Bước 3: Chạy Integration Test tại API Gateway (nạp Stub Runner kiểm thử định tuyến & filters)
.\gradlew.bat :api-gateway:test
```

> [!NOTE]
> File [`api-gateway/build.gradle`](../api-gateway/build.gradle) đã được cấu hình tự động: `tasks.named('test') { dependsOn ':catalog-service:publishToMavenLocal' }`. Do đó khi bạn chạy lệnh `:api-gateway:test`, Gradle sẽ tự động build và cập nhật stub của Catalog mới nhất.

---

### 5.3. Chạy toàn bộ Mono-repo Test Suite

Để đảm bảo toàn bộ mã nguồn không phát sinh lỗi hồi quy (regression) trước khi tạo Pull Request:

```powershell
.\gradlew.bat test
```

---

### 5.4. Xem báo cáo kiểm thử HTML Report

Sau khi chạy xong test, Gradle tự động tạo các báo cáo đồ họa trực quan tại:
- **Báo cáo tổng hợp Mono-repo:** `build/reports/tests/test/index.html`
- **Báo cáo từng service:** `<service-name>/build/reports/tests/test/index.html`
- **Báo cáo Contract Test:** `catalog-service/build/reports/tests/contractTest/index.html`

Mở báo cáo bằng trình duyệt để xem tỷ lệ pass/fail, thời gian thực thi của từng test case:
```powershell
Start-Process "build\reports\tests\test\index.html"
```

---

## ❓ 6. Bảng Mã Lỗi Phổ Biến & Hướng Dẫn Khắc Phục (Troubleshooting & FAQs)

| Mã lỗi HTTP | Nguyên nhân phổ biến | Cách khắc phục |
| :---: | :--- | :--- |
| **`400 Bad Request`** | Header `X-Tenant-Id` không đúng chuẩn UUID, hoặc body thiếu trường bắt buộc (`@Valid`). | Kiểm tra định dạng `X-Tenant-Id` phải là UUID (ví dụ `11111111-1111-1111-1111-111111111111`). Kiểm tra thông báo chi tiết trong payload `ApiResponse.error`. |
| **`401 Unauthorized`** | - Chưa đính kèm `Authorization: Bearer <token>`.<br>- Token đã hết hạn (`exp`) hoặc bị thu hồi (nằm trong Redis blacklist).<br>- Nhập sai username hoặc PIN (hoặc nhầm Header `X-Tenant-Id` của quán khác). | Đăng nhập lại để lấy token mới. Đảm bảo đúng Header `X-Tenant-Id` của quán tương ứng. |
| **`403 Forbidden`** | Người dùng không đủ quyền thực hiện hành vi (`@PreAuthorize`). Ví dụ nhân viên `CASHIER` cố tình gọi API tạo món ăn (`hasRole('OWNER')`). | Sử dụng token của tài khoản có vai trò phù hợp (`OWNER` hoặc `SUPER_ADMIN`). |
| **`404 Not Found`** | Gọi sai URL endpoint hoặc không tìm thấy Entity (`productId`, `tenantId`). | Kiểm tra lại đường dẫn API hoặc kiểm tra dữ liệu trong database qua Adminer (`http://localhost:8085`). |
| **`409 Conflict`** | Trùng lặp `tenantCode`, `email`, `phone`, trùng `username` trong cùng quán, hoặc trùng nguyên liệu trong công thức BOM. | Đổi giá trị dữ liệu đầu vào hoặc kiểm tra bản ghi đã tồn tại. |
| **`422 Unprocessable`** | Đơn vị đo lường trong công thức không tương thích với đơn vị lưu kho (ví dụ `g` sang `ml` mà không có `customFactor`). | Cung cấp đơn vị cùng nhóm đo lường hoặc bổ sung hệ số quy đổi `customFactor`. |
| **`429 Too Many Requests`** | Gửi request vượt quá giới hạn Token Bucket Rate Limiting của Gateway. | Chờ 1 giây theo header `Retry-After: 1` hoặc tăng ngưỡng `burst-capacity` trong file cấu hình Gateway. |
| **`503 Service Unavailable`** | Dịch vụ phụ thuộc (Catalog, Inventory) đang bị tắt hoặc không phản hồi. | Kiểm tra terminal của service phụ thuộc xem đã khởi động sẵn sàng chưa. |
| **Kết nối DB bị từ chối** | Container `bf-postgres` chưa khởi động hoặc chưa xong khởi tạo. | Chạy lệnh `docker compose -f infra/docker-compose.yml up -d` và chờ 5-10 giây để PostgreSQL sẵn sàng nhận kết nối. |
| **Lỗi Contract Stub** | Chạy test Gateway bị báo không tìm thấy stub `com.bf:catalog-service:+:stubs:8081`. | Chạy lệnh: `.\gradlew.bat :catalog-service:verifierStubsJar :catalog-service:publishToMavenLocal`. |

---

> [!TIP]
> **Tài liệu tham khảo chuyên sâu:**
> - Luồng Đa khách thuê & Log Hibernate: 👉 [**04-developer-guides/manual-testing-guide.md**](04-developer-guides/manual-testing-guide.md)
> - Luồng Contract Testing chi tiết: 👉 [**04-developer-guides/contract-testing-guide.md**](04-developer-guides/contract-testing-guide.md)
> - Hướng dẫn vận hành hạ tầng Docker: 👉 [**RUN_GUIDE.md**](RUN_GUIDE.md)
