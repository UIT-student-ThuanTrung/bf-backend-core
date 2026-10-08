# bf-backend-core

Mono-repo backend microservices cho Business Platform (`bf`), được xây dựng trên nền tảng **Spring Boot 4.x**, **Spring Cloud 2025.x**, **Java 21 (LTS)** và quản trị build bởi **Gradle Multi-project Build**.

---

## 📌 Cấu trúc dự án (Modules)

Hệ thống bao gồm 10 subprojects:
- `api-gateway`: API Gateway trung tâm định tuyến request
- `auth-service`: Quản lý xác thực và phân quyền người dùng
- `catalog-service`: Quản lý danh mục sản phẩm / dịch vụ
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

Dự án cung cấp sẵn cấu hình Docker Compose trong thư mục [`infra/`](infra/):
```bash
# Khởi động các dịch vụ phụ trợ (PostgreSQL, Redis, Kafka, ...)
docker compose -f infra/docker-compose.yml up -d

# Tắt hạ tầng
docker compose -f infra/docker-compose.yml down
```