# 🏛️ Tổng Quan Kiến Trúc Hệ Thống (System Overview)

## 1. Mục Đích Nghiệp Vụ (Business Purpose)

**`bf-backend-core`** là nền tảng backend microservices phục vụ hệ sinh thái quản lý kinh doanh F&B (Nhà hàng, Quán cafe, Trà sữa) theo mô hình **SaaS Multi-tenant** (tương tự KiotViet/iPOS).

Hệ thống được thiết kế để giải quyết các bài toán vận hành cốt lõi:
1. **Quản trị đa gian hàng (Multi-store Management):** Một chủ thương hiệu có thể đăng ký tài khoản và sở hữu, vận hành nhiều chi nhánh / gian hàng độc lập.
2. **Vận hành tại điểm bán (Point of Sale - POS & KDS):** Thiết bị bán hàng (Web POS), máy tính bảng bếp (KDS), và thiết bị kho dùng chung chỉ cần nhập mã cửa hàng (`tenantCode`) và mã PIN 4 số của nhân viên để bắt đầu ca làm việc.
3. **Mở rộng theo kiến trúc Microservices:** Tách biệt các miền nghiệp vụ (Định danh, Thực đơn, Đơn hàng, Tồn kho, Bếp, Bàn ăn, Dòng tiền) để các nhóm kỹ sư có thể phát triển và triển khai độc lập.

---

## 2. Bức Tranh Kiến Trúc Tổng Thể (System Architecture Topology)

Hệ thống triển khai theo mô hình microservices với API Gateway trung tâm làm điểm tiếp nhận duy nhất:

```mermaid
flowchart TD
    subgraph Clients["Frontend Clients"]
        WebPOS["Web POS (Next.js :3000)"]
        TabletKDS["Tablet KDS (Bếp)"]
        AdminPortal["Admin Web (Chủ quán)"]
    end

    subgraph Edge["Tầng Gateway & Bảo Vệ"]
        Gateway["api-gateway\n(Spring Cloud Gateway WebFlux :8080)"]
    end

    subgraph CoreServices["Tầng Microservices Nghiệp Vụ"]
        Auth["auth-service :8083\n(Xác thực & Multi-tenancy)"]
        Catalog["catalog-service :8081\n(Danh mục món ăn & Contracts)"]
        Order["order-service :8082\n(Quản lý đơn hàng - Planned)"]
        Kitchen["kitchen-service\n(Màn hình bếp KDS - Planned)"]
        Inventory["inventory-service\n(Quản lý kho - Planned)"]
        Table["table-service\n(Sơ đồ bàn - Planned)"]
        Cashflow["cashflow-service\n(Dòng tiền & Thu chi - Planned)"]
        Recipe["recipe-service\n(Công thức định lượng - Planned)"]
        AI["ai-service\n(Trợ lý & Dự báo AI - Planned)"]
    end

    subgraph Infrastructure["Tầng Hạ Tầng & Dữ Liệu"]
        Postgres[("PostgreSQL 15 :5432\n(Database-per-Service)")]
        RedisCache[("Redis 7 :6379\n(Rate Limit & Cache)")]
        RabbitMQBroker[("RabbitMQ 3.12 :5672\n(AMQP Message Broker)")]
    end

    Clients -->|HTTP / JSON| Gateway
    Gateway -->|Correlation ID / CORS / Rate Limit| RedisCache
    
    Gateway -->|Forward /api/v1/auth/**| Auth
    Gateway -->|Forward /api/v1/products/**| Catalog
    Gateway -.->|Forward /api/v1/orders/**| Order

    Auth -->|JPA / Flyway| Postgres
    Catalog -.->|Tương lai| Postgres
    Order -.->|Tương lai| RabbitMQBroker
    RabbitMQBroker -.->|Tương lai| Kitchen
```

---

## 3. Công Nghệ Đã Được Xác Nhận (Confirmed Tech Stack)

Dựa trên cấu hình thực tế trong repository:

| Thành phần | Công nghệ / Thư viện | Bằng chứng mã nguồn |
| :--- | :--- | :--- |
| **Java Runtime** | Java 21 (LTS), Gradle Java Toolchain | [`build.gradle`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/build.gradle#L16-L19) |
| **Frameworks** | Spring Boot 4.1.1, Spring Cloud BOM `2025.1.3` | [`build.gradle`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/build.gradle#L2-L29) |
| **Build Tool** | Gradle Multi-project monorepo | [`settings.gradle`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/settings.gradle#L1-L13) |
| **Gateway & Reactive** | Spring Cloud Gateway Server WebFlux, Project Reactor | [`api-gateway/build.gradle`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/api-gateway/build.gradle#L2) |
| **API Documentation** | SpringDoc OpenAPI 3.0 (v2.8.5) gom tài liệu tập trung | [`api-gateway/build.gradle`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/api-gateway/build.gradle#L3) |
| **Contract Testing** | Spring Cloud Contract Verifier (4.2.0) & Stub Runner | [`catalog-service/build.gradle`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/catalog-service/build.gradle#L12) |
| **Cơ sở dữ liệu** | PostgreSQL 15 Alpine, Flyway Database Migration | [`infra/docker-compose.yml`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/infra/docker-compose.yml#L6-L19)<br>[`auth-service/build.gradle`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/build.gradle#L7-L9) |
| **Cache & Giới hạn tải** | Redis 7 Alpine, Spring Data Redis Reactive, Token Bucket Lua Script | [`api-gateway/build.gradle`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/api-gateway/build.gradle#L4) |
| **Message Broker** | RabbitMQ 3.12 (Hạ tầng sẵn sàng trong docker-compose) | [`infra/docker-compose.yml`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/infra/docker-compose.yml#L44-L57) |
| **Object Mapping** | MapStruct 1.6.0 + Lombok Binding | [`auth-service/build.gradle`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/auth-service/build.gradle#L11-L13) |

---

## 4. Mô Hình Quản Trị Dữ Liệu (Database-per-Service Pattern)

Hệ thống kiên quyết tuân thủ nguyên tắc kiến trúc Microservices: **Mỗi service sở hữu cơ sở dữ liệu riêng, không truy cập bảng của nhau trực tiếp**.

Bằng chứng tại file cấu hình khởi tạo hạ tầng [`infra/init-databases.sql`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/infra/init-databases.sql):
```sql
-- Khởi tạo cơ sở dữ liệu riêng biệt cho từng microservice
CREATE DATABASE auth_db;
CREATE DATABASE catalog_db;
CREATE DATABASE order_db;
```

- **`auth_db`:** Đang hoạt động, sở hữu các bảng `tenants`, `users`, `roles`, `user_roles`. Quản lý bằng Flyway migrations (`V1` đến `V4`).
- **`catalog_db`:** Dành riêng cho `catalog-service` khi chuyển đổi từ in-memory sang persistence.
- **`order_db`:** Dành riêng cho `order-service` khi phát triển tính năng đơn hàng.

---

## 5. Bảng Trạng Thái Triển Khai Của Các Service (Current Status)

| Tên Service | Port | Trạng thái Code | Trách nhiệm chính hiện tại |
| :--- | :--- | :--- | :--- |
| **`api-gateway`** | `8080` | **Đang hoạt động** | Tiếp nhận toàn bộ request, Rate limiting, CORS, gộp Swagger UI |
| **`auth-service`** | `8083` | **Đang hoạt động** | Đăng ký gian hàng, giải quyết mã định danh, tài khoản nhân viên PIN |
| **`catalog-service`** | `8081` | **Đang hoạt động** | Quản lý sản phẩm (in-memory provider), xuất bản contract stubs |
| **`order-service`** | `8082` | *Khung (Placeholder)* | Đã có port dự kiến và DB `order_db` |
| **`inventory-service`**| - | *Khung (Placeholder)* | Quản lý kho và tồn kho nguyên liệu |
| **`kitchen-service`**  | - | *Khung (Placeholder)* | Hiển thị màn hình chế biến cho bếp |
| **`table-service`**    | - | *Khung (Placeholder)* | Quản lý sơ đồ và trạng thái bàn |
| **`cashflow-service`** | - | *Khung (Placeholder)* | Sổ quỹ và đối soát dòng tiền |
| **`recipe-service`**   | - | *Khung (Placeholder)* | Công thức món và định lượng |
| **`ai-service`**       | - | *Khung (Placeholder)* | Tính năng trí tuệ nhân tạo |

---

## 6. Giao Tiếp Giữa Các Service (Inter-Service Communication)

1. **Giao tiếp Đồng bộ (Synchronous REST):**
   - Client gọi vào `api-gateway:8080`. Gateway định tuyến dựa trên cấu hình [`GatewayRoutesConfig.java`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/api-gateway/src/main/java/com/bf/gateway/config/GatewayRoutesConfig.java) bằng biến môi trường (ví dụ: `AUTH_SERVICE_URL`, `CATALOG_SERVICE_URL`).
   - Kiểm thử tương thích không phụ thuộc runtime bằng **Spring Cloud Contract** (xem hướng dẫn tại [`docs/04-developer-guides/contract-testing-guide.md`](../04-developer-guides/contract-testing-guide.md)).
2. **Giao tiếp Bất đồng bộ (Asynchronous Event-Driven):**
   - *Hiện trạng:* Hạ tầng RabbitMQ container đã sẵn sàng hoạt động tại cổng `5672`. 
   - *Kế hoạch:* Khi phát triển `order-service` và `kitchen-service`, sự kiện tạo đơn và đổi trạng thái món sẽ được gửi nhận qua RabbitMQ Exchange/Queue để bảo đảm tính phân tách và chịu tải cao.

