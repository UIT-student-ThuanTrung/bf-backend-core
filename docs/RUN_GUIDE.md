# 🚀 Hướng Dẫn Khởi Chạy Toàn Bộ Hệ Thống Microservices

Tài liệu này hướng dẫn chi tiết quy trình khởi động toàn bộ nền tảng backend **Business Platform (`bf`)** từ tầng cơ sở hạ tầng (Database, Cache, Message Broker) đến tầng ứng dụng (API Gateway và các Microservices).

---

## 📌 1. Danh Sách Dịch Vụ & Port Mặc Định

| Dịch vụ / Container | Công nghệ | Cổng (Port) | Chức năng chính |
| :--- | :--- | :--- | :--- |
| **`api-gateway`** | Spring Cloud Gateway (WebFlux) | `8080` | Entrypoint duy nhất, gom Swagger UI, định tuyến API |
| **`catalog-service`** | Spring Boot Web (MVC) | `8081` | Quản lý danh mục món ăn, thực đơn |
| **`order-service`** | Spring Boot Web | `8082` | Quản lý đơn hàng |
| **`auth-service`** | Spring Boot Web | `8083` | Xác thực JWT & phân quyền người dùng |
| **`bf-postgres`** | PostgreSQL 15 | `5432` | Cơ sở dữ liệu quan hệ chính |
| **`bf-redis`** | Redis 7 | `6379` | Bộ nhớ đệm (Cache) & Pub/Sub |
| **`bf-rabbitmq`** | RabbitMQ 3.12 | `5672` / `15672` | AMQP Message Broker & Dashboard quản trị UI |
| **`bf-adminer`** | Adminer Web UI | `8085` | Giao diện quản lý Database qua trình duyệt |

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

* **Terminal 1 – Chạy Microservice Backend (Catalog Service - Port 8081):**
  ```bash
  # Windows
  .\gradlew.bat :catalog-service:bootRun

  # Linux / macOS
  ./gradlew :catalog-service:bootRun
  ```

* **Terminal 2 – Chạy Central API Gateway (Port 8080):**
  ```bash
  # Windows
  .\gradlew.bat :api-gateway:bootRun

  # Linux / macOS
  ./gradlew :api-gateway:bootRun
  ```

* *(Khi chạy thêm các service con khác, mở thêm Terminal tương ứng):*
  ```bash
  .\gradlew.bat :order-service:bootRun
  .\gradlew.bat :auth-service:bootRun
  ```

---

### Cách 2: Chạy từ file JAR đã đóng gói

Sau khi hoàn thành Bước 2 (`build`), bạn có thể chạy trực tiếp bằng lệnh `java -jar`:

```bash
# Terminal 1: Catalog Service
java -jar catalog-service/build/libs/catalog-service-0.0.1-SNAPSHOT.jar

# Terminal 2: API Gateway
java -jar api-gateway/build/libs/api-gateway-0.0.1-SNAPSHOT.jar
```

---

### Cách 3: Tự động khởi chạy đồng thời nhiều service

#### Trên Windows (PowerShell Script):
Chạy lệnh sau trong PowerShell để tự động mở các cửa sổ console riêng cho từng service:

```powershell
# Mở Catalog Service trong cửa sổ mới
Start-Process powershell -ArgumentList "-NoExit", "-Command", ".\gradlew.bat :catalog-service:bootRun"

# Mở API Gateway trong cửa sổ mới
Start-Process powershell -ArgumentList "-NoExit", "-Command", ".\gradlew.bat :api-gateway:bootRun"
```

#### Trên Linux / macOS (Bash background process):
```bash
./gradlew :catalog-service:bootRun &
./gradlew :api-gateway:bootRun &
```

---

## 🧪 6. Bước 4: Kiểm Tra & Trải Nghiệm Hệ Thống

Khi các service đã sẵn sàng:

### 1. Truy cập Swagger UI tập trung tại Gateway
- Mở trình duyệt tại địa chỉ: **[http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html)**
- Sử dụng menu **Select a definition** ở góc trên bên phải để chuyển đổi giữa các service:
  - `Catalog Service`
  - `Order Service`
  - `Auth Service`

### 2. Thực hiện Test gọi API trực tiếp (Dev Test)
- Trong tài liệu `Catalog Service`, mở rộng endpoint:
  ```http
  GET /api/v1/products/{id}
  ```
- Nhấn **Try it out** > Nhập `id = 1` > Nhấn **Execute**.
- Request sẽ được gửi tới: `http://localhost:8080/api/v1/products/1` và được Gateway định tuyến chuyển tiếp về `catalog-service:8081` trả về kết quả:
  ```json
  {
    "id": 1,
    "name": "Special Pho Bo",
    "price": 65000.0,
    "status": "AVAILABLE",
    "description": "Traditional Vietnamese beef noodle soup"
  }
  ```

### 3. Kiểm tra các OpenAPI Spec endpoints
- **Spec thông qua Gateway**: [http://localhost:8080/v3/api-docs/catalog-service](http://localhost:8080/v3/api-docs/catalog-service)
- **Spec trực tiếp tại service con**: [http://localhost:8081/v3/api-docs](http://localhost:8081/v3/api-docs)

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

## 🔬 7. Bước 5: Chạy Kiểm Thử Tự Động (Contract, Filter & Rate Limiting Tests)

Để xác thực tính tương thích hợp đồng, bộ lọc bảo mật và rate limiting của API Gateway mà không cần khởi động hệ thống runtime:

```bash
# 1. Sinh và chạy contract tests tại Provider (Catalog Service)
.\gradlew.bat :catalog-service:contractTest

# 2. Đóng gói & xuất bản Stub JAR lên kho cục bộ (~/.m2)
.\gradlew.bat :catalog-service:verifierStubsJar :catalog-service:publishToMavenLocal

# 3. Chạy Integration Test tại API Gateway (bao gồm Stub Runner, Filters Pipeline & Token Bucket Rate Limiter)
.\gradlew.bat :api-gateway:test

# 4. Chạy toàn bộ test suite của 10 services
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

