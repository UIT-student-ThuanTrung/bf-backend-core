# 🚀 Hướng Dẫn Khởi Chạy Toàn Bộ Hệ Thống Microservices

Tài liệu này hướng dẫn chi tiết quy trình khởi động toàn bộ nền tảng backend **Business Platform (`bf`)** từ tầng cơ sở hạ tầng (Database, Cache, Message Broker) đến tầng ứng dụng (API Gateway và các Microservices).

---

## 📌 1. Danh Sách Dịch Vụ & Port Mặc Định

| Dịch vụ / Container | Công nghệ | Cổng (Port) | Chức năng chính |
| :--- | :--- | :--- | :--- |
| **`api-gateway`** | Spring Cloud Gateway (WebFlux) | `8080` | Entrypoint duy nhất, gom Swagger UI, định tuyến API, Rate limiting |
| **`catalog-service`** | Spring Boot Web (MVC) | `8081` | Quản lý danh mục món ăn, Provider trong Contract Testing |
| **`order-service`** | Spring Boot Web | `8082` | Quản lý đơn hàng (Đã cấu hình routing & DB `order_db`) |
| **`auth-service`** | Spring Boot Web (JPA + Security) | `8083` | Đăng ký gian hàng, nhân viên PIN, cấp RSA-256 JWT, JWKS, cô lập tenant |
| **`recipe-service`** | Spring Boot Web (JPA + Security) | `8084` | Quản lý định lượng & công thức BOM sản phẩm (`recipe_db`), UoM conversion, deduction preview |
| **`table-service`** | Spring Boot Web (JPA + Redis) | `8085` | Quản lý khu vực, sơ đồ bàn ăn (`table_db`) & WebSocket bàn |
| **`kitchen-service`** | Spring Boot Web | `8086` | Quản lý trạm bếp, chế biến KDS (`kitchen_db`) & WebSocket bếp |
| **`cashflow-service`** | Spring Boot Web | `8087` | Quản lý dòng tiền, sổ quỹ và ca làm việc (`cashflow_db`) |
| **`inventory-service`** | Spring Boot Web (JDBC) | `8089` | Quản lý kho hàng, nhập xuất, kiểm kê (`inventory_db`) |
| **`common-library`** | Java Library (Gradle module) | - | Module dùng chung: `TenantContextHolder` quản lý context ThreadLocal |
| **`bf-postgres`** | PostgreSQL 15 | `5432` | Cơ sở dữ liệu quan hệ (Database-per-Service) |
| **`bf-redis`** | Redis 7 | `6379` | Token Bucket Rate Limiting, Cache & WebSocket Pub/Sub |
| **`bf-rabbitmq`** | RabbitMQ 3.12 | `5672` / `15672` | AMQP Message Broker & Dashboard quản trị UI |
| **`bf-adminer`** | Adminer Web UI | `8088` | Giao diện quản lý Database qua trình duyệt |

---

## ⚙️ 2. Yêu Cầu Môi Trường (Prerequisites)

- **JDK**: Java 21 (LTS) trở lên.
- **Docker & Docker Compose**: Để khởi chạy các dịch vụ hạ tầng phụ trợ.
- **Gradle**: Dự án đã tích hợp sẵn Gradle Wrapper (`gradlew` / `gradlew.bat`), không cần cài đặt Gradle riêng.

---

## 🐳 3. Bước 1: Khởi Động Hạ Tầng Bổ Trợ (Docker Compose)

Khởi chạy PostgreSQL, Redis, RabbitMQ và Adminer:

```bash
docker compose -f infra/docker-compose.yml up -d
```

### Kiểm tra trạng thái hạ tầng:
```bash
docker compose -f infra/docker-compose.yml ps
```

- Giao diện quản trị RabbitMQ: [http://localhost:15672](http://localhost:15672) (User/Pass: `guest`/`guest`)
- Giao diện quản trị Database Adminer: [http://localhost:8085](http://localhost:8085)
  - **Hệ thống (System):** `PostgreSQL`
  - **Máy chủ (Server):** `bf-postgres` (hoặc `localhost` nếu mở từ máy host)
  - **Tài khoản / Mật khẩu:** `postgres` / `secretpassword`
  - **Cơ sở dữ liệu (Database):** `auth_db` (chứa dữ liệu của `auth-service`) hoặc `postgres`

> 💡 **Lưu ý tránh xung đột port**: Cổng ngoài của `bf-adminer` được đặt ở `8085` để dành riêng port `8080` cho `api-gateway`.

---

## 🏗️ 4. Bước 2: Build & Đóng Gói Toàn Bộ Hệ Thống

Trước khi khởi chạy các microservices, thực hiện build và đóng gói toàn bộ mã nguồn:

```bash
# Trên Windows PowerShell:
.\gradlew.bat clean build -x test

# Trên Linux / macOS:
./gradlew clean build -x test
```

Lệnh trên sẽ biên dịch toàn bộ subprojects và sinh các file JAR thực thi vào thư mục `<service-name>/build/libs/`.

---

## 💻 5. Bước 3: Các Phương Thức Khởi Chạy Ứng Dụng

### Cách 1: Chạy trực tiếp bằng Gradle (`bootRun`) trong các Terminal riêng biệt

Mở các cửa sổ Terminal riêng cho từng service:

* **Terminal 1 – Chạy Auth Service (Port 8083):**
  ```bash
  # Windows
  .\gradlew.bat :auth-service:bootRun

  # Linux / macOS
  ./gradlew :auth-service:bootRun
  ```

* **Terminal 2 – Chạy Catalog Service (Port 8081):**
  ```bash
  # Windows
  .\gradlew.bat :catalog-service:bootRun

  # Linux / macOS
  ./gradlew :catalog-service:bootRun
  ```

* **Terminal 3 – Chạy Recipe Service (Port 8084):**
  ```bash
  # Windows
  .\gradlew.bat :recipe-service:bootRun

  # Linux / macOS
  ./gradlew :recipe-service:bootRun
  ```

* **Terminal 4 – Chạy Central API Gateway (Port 8080):**
  ```bash
  # Windows
  .\gradlew.bat :api-gateway:bootRun

  # Linux / macOS
  ./gradlew :api-gateway:bootRun
  ```

---

### Cách 2: Chạy từ file JAR đã đóng gói

Sau khi hoàn thành Bước 2 (`build`), bạn có thể chạy trực tiếp bằng lệnh `java -jar`:

```bash
# Terminal 1: Auth Service
java -jar auth-service/build/libs/auth-service-0.0.1-SNAPSHOT.jar

# Terminal 2: Catalog Service
java -jar catalog-service/build/libs/catalog-service-0.0.1-SNAPSHOT.jar

# Terminal 3: Recipe Service
java -jar recipe-service/build/libs/recipe-service-0.0.1-SNAPSHOT.jar

# Terminal 4: API Gateway
java -jar api-gateway/build/libs/api-gateway-0.0.1-SNAPSHOT.jar
```

---

### Cách 3: Tự động khởi chạy đồng thời các service trên Windows (PowerShell)

Chạy lệnh sau trong PowerShell để tự động mở các cửa sổ console riêng cho từng service:

```powershell
# Mở Auth Service
Start-Process powershell -ArgumentList "-NoExit", "-Command", ".\gradlew.bat :auth-service:bootRun"

# Mở Catalog Service
Start-Process powershell -ArgumentList "-NoExit", "-Command", ".\gradlew.bat :catalog-service:bootRun"

# Mở Recipe Service
Start-Process powershell -ArgumentList "-NoExit", "-Command", ".\gradlew.bat :recipe-service:bootRun"

# Mở API Gateway
Start-Process powershell -ArgumentList "-NoExit", "-Command", ".\gradlew.bat :api-gateway:bootRun"
```

#### Trên Linux / macOS (Bash background process):
```bash
./gradlew :auth-service:bootRun &
./gradlew :catalog-service:bootRun &
./gradlew :recipe-service:bootRun &
./gradlew :api-gateway:bootRun &
```

---

## 🧪 6. Bước 4: Kiểm Tra & Trải Nghiệm Hệ Thống

Khi các service đã sẵn sàng:

### 1. Truy cập Swagger UI tập trung tại Gateway
- Mở trình duyệt tại địa chỉ: **[http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html)**
- Sử dụng menu **Select a definition** ở góc trên bên phải để chuyển đổi giữa các service:
  - `Auth Service` (Đăng ký gian hàng, nhân viên, đăng nhập PIN, JWKS)
  - `Catalog Service` (Danh mục món ăn)
  - `Order Service` (Đơn hàng)
  - `Recipe Service` (Công thức sản phẩm, định lượng BOM, UoM conversion, trừ kho dự kiến)
- Hoặc truy cập trực tiếp Swagger UI của từng service con:
  - Auth Service: **[http://localhost:8083/swagger-ui.html](http://localhost:8083/swagger-ui.html)**
  - Catalog Service: **[http://localhost:8081/swagger-ui.html](http://localhost:8081/swagger-ui.html)**
  - Recipe Service: **[http://localhost:8084/swagger-ui.html](http://localhost:8084/swagger-ui.html)**

### 2. Thực hiện Test gọi API trực tiếp (Dev Test)

#### a) Kiểm tra Catalog Service qua Gateway:
- Mở rộng endpoint: `GET /api/v1/products/{id}`
- Nhấn **Try it out** > Nhập `id = 1` > Nhấn **Execute**.
- Request gửi tới `http://localhost:8080/api/v1/products/1` và được Gateway chuyển tiếp về `catalog-service:8081`:
  ```json
  {
    "id": 1,
    "name": "Special Pho Bo",
    "price": 65000.0,
    "status": "AVAILABLE",
    "description": "Traditional Vietnamese beef noodle soup"
  }
  ```

#### b) Kiểm tra Auth Service & JWKS Public Key Endpoint:
- Lấy danh sách Public Key xác minh JWT (JWKS):
  ```bash
  curl -i http://localhost:8080/api/v1/auth/.well-known/jwks.json
  # Hoặc trực tiếp:
  curl -i http://localhost:8083/.well-known/jwks.json
  ```
  *Kết quả*: Trả về JSON Web Key Set chứa RSA 2048-bit Public Key với `alg: "RS256"`, `kid: "bf-auth-key-v1"`.

#### c) Kịch bản Kiểm Thử Đa Khách Thuê & Đăng Nhập Nhân Viên (Multi-Tenant & PIN Auth):
- Để thực hành kịch bản kiểm thử toàn diện (Đăng ký 2 quán cạnh tranh, tạo nhân viên trùng tên, đăng nhập PIN lấy RSA-256 JWT và kiểm chứng cơ chế chặn truy cập chéo của Hibernate Filter), xem chi tiết tại:
  👉 [**04-developer-guides/manual-testing-guide.md**](04-developer-guides/manual-testing-guide.md).

### 3. Kiểm tra các OpenAPI Spec endpoints
- **Spec thông qua Gateway**: 
  - Catalog: [http://localhost:8080/v3/api-docs/catalog-service](http://localhost:8080/v3/api-docs/catalog-service)
  - Auth: [http://localhost:8080/v3/api-docs/auth-service](http://localhost:8080/v3/api-docs/auth-service)
  - Recipe: [http://localhost:8080/v3/api-docs/recipe-service](http://localhost:8080/v3/api-docs/recipe-service)
- **Spec trực tiếp tại service con**: 
  - Catalog: [http://localhost:8081/v3/api-docs](http://localhost:8081/v3/api-docs)
  - Auth: [http://localhost:8083/v3/api-docs](http://localhost:8083/v3/api-docs)
  - Recipe: [http://localhost:8084/v3/api-docs](http://localhost:8084/v3/api-docs)

### 4. Kiểm tra Filters Pipeline & Rate Limiting bằng cURL / PowerShell
- **Kiểm tra Correlation ID & Rate Limiting Headers**:
  ```bash
  curl -i http://localhost:8080/api/v1/products/1
  ```
  *Headers trả về sẽ có*: `X-Request-Id`, `X-RateLimit-Remaining`, `X-RateLimit-Replenish-Rate`, `X-RateLimit-Burst-Capacity`.

- **Kiểm tra chặn Path Traversal (HTTP 400)**:
  ```bash
  curl -i http://localhost:8080/api/v1/products/../secret
  ```

- **Kiểm tra chặn Client bị cấm (HTTP 403)**:
  ```bash
  curl -i -H "X-Blocked-Client: true" http://localhost:8080/api/v1/products/1
  ```

- **Kiểm tra kích hoạt HTTP 429 Too Many Requests**:
  Gửi liên tục vượt quá Burst Capacity cấu hình (mặc định 20 request/giây), Gateway sẽ trả về `HTTP 429` kèm header `Retry-After: 1`.

---

## 🔬 7. Bước 5: Chạy Kiểm Thử Tự Động (Automated Test Suites)

Hệ thống hỗ trợ kiểm thử tự động toàn diện từ unit test, slice test, integration test đến contract test:

```bash
# 1. Chạy test cho Thư viện dùng chung (common-library)
.\gradlew.bat :common-library:test

# 2. Chạy test cho Dịch vụ định danh (auth-service) - bao gồm JWT, JWKS, PIN, và Hibernate Tenant Filter
.\gradlew.bat :auth-service:test

# 3. Sinh và chạy contract tests tại Provider (catalog-service)
.\gradlew.bat :catalog-service:contractTest

# 4. Đóng gói & xuất bản Stub JAR lên kho cục bộ (~/.m2)
.\gradlew.bat :catalog-service:verifierStubsJar :catalog-service:publishToMavenLocal

# 5. Chạy Integration Test tại API Gateway (bao gồm Stub Runner, Filters Pipeline & Token Bucket Rate Limiter)
.\gradlew.bat :api-gateway:test

# 6. Chạy test cho Dịch vụ định lượng công thức (recipe-service) - 100 tests (E2E Integration, Edge Cases, Catalog Contract Consumer, Security, UoM Engine)
.\gradlew.bat :recipe-service:test

# 7. Chạy toàn bộ test suite của toàn bộ mono-repo
.\gradlew.bat test
```

---

## 🛑 8. Tắt Hệ Thống

1. Nhấn `Ctrl + C` tại các terminal đang chạy `bootRun` hoặc tiến trình Java.
2. Tắt các container hạ tầng:
   ```bash
   docker compose -f infra/docker-compose.yml down
   ```
   *(Thêm cờ `-v` nếu muốn xóa sạch database volume: `docker compose -f infra/docker-compose.yml down -v`)*

