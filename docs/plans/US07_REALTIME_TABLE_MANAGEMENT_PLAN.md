# 📋 Kế Hoạch Triển Khai Kỹ Thuật: US-07 (Cập Nhật: Dùng RestClient Đồng Bộ)
# Xem và Thao Tác Trên Sơ Đồ Bàn Theo Thời Gian Thực (Real-time Table Management)

> **User Story:** US-07 - Xem và thao tác trên sơ đồ bàn theo thời gian thực (Real-time)  
> **Epic:** `EP03 - Bán hàng tại POS & Quản lý bàn`  
> **Mức độ ưu tiên:** `Bắt buộc (P1 - MVP)`  
> **Actor:** Thu ngân / Phục vụ bàn (`CASHIER` / `WAITER`)  
> **Nền tảng mục tiêu:** `Web POS (Desktop / Tablet)` & Backend Microservices  
> **Công nghệ giao tiếp liên dịch vụ (Inter-service):** **Spring `RestClient` (Đồng bộ, đơn giản, không dùng Message Broker/RabbitMQ)**  
> **Công nghệ giao tiếp Client:** **Spring WebSocket + STOMP (Đẩy thời gian thực xuống Web POS)**  
> **Phạm vi dịch vụ:** `table-service` (mới), `api-gateway`, `order-service`, `common-library`

---

## 🎯 1. Tổng Quan Nghiệp Vụ & Mục Tiêu Kỹ Thuật (Business Context & Goals)

### 1.1. Bối cảnh & Nhu cầu thực tế (Why & Value)
Trong môi trường nhà hàng, quán cà phê, trà sữa phục vụ tại chỗ:
1. **Yêu cầu quan sát tức thời (Zero Latency):** Thu ngân và nhân viên phục vụ cần nhìn thấy ngay bàn nào đang trống (`AVAILABLE`), bàn nào đang có khách (`OCCUPIED`), bàn nào khách đã yêu cầu thanh toán (`BILLING`), hoặc đã được đặt trước (`RESERVED`) mà **tuyệt đối không phải tải lại trang (F5/Reload)**.
2. **Cập nhật đa thiết bị đồng bộ (Multi-device Sync):** Khi thu ngân A mở bàn tạo đơn trên máy POS, tablet của phục vụ B và các máy POS khác phải lập tức chuyển màu trạng thái bàn trong vòng **dưới 150ms**.
3. **Hiển thị thông tin tổng quan hữu ích:** Nhân viên không chỉ thấy màu sắc mà cần biết ngay: tên bàn, số ghế, tổng tiền tạm tính hiện tại của bàn, và **thời gian khách đã ngồi** (để chủ động phục vụ nước lọc, dọn đĩa hoặc nhắc nhở khi đến giờ giới hạn ca).
4. **Kiến trúc đồng bộ & đơn giản (RestClient Pattern):** Thay vì dựng hạ tầng Message Broker phức tạp (RabbitMQ) dễ phát sinh lỗi rớt tin nhắn hoặc khó debug, toàn bộ giao tiếp giữa `order-service` và `table-service` được thực hiện trực tiếp thông qua **Spring `RestClient`** kèm chữ ký xác thực nội bộ `X-Internal-Secret`.
5. **Chịu lỗi mạng & Tự phục hồi (Resilience):** Khi mạng Wi-Fi tại quán chập chờn, kết nối WebSocket bị đứt thì giao diện POS phải cảnh báo trực quan cho nhân viên, tự động kết nối lại (auto-reconnect) và tự động kéo snapshot mới nhất để bù đắp các sự kiện bị lỡ (full-sync reconciliation).

---

## 📐 2. Tiêu Chí Nghiệm Thu Chi Tiết (Acceptance Criteria - AC)

```mermaid
flowchart TD
    US["US-07: Sơ đồ bàn Real-time (RestClient)"] --> AC1["AC-01: Tải sơ đồ bàn & Phân nhóm khu vực"]
    US --> AC2["AC-02: Đồng bộ trạng thái Real-time (WebSocket/STOMP)"]
    US --> AC3["AC-03: Thẻ thông tin bàn chi tiết (Tên, Tiền, Thời gian ngồi)"]
    US --> AC4["AC-04: Xử lý Mất kết nối & Tự động Resync"]
    US --> AC5["AC-05: Chống xung đột đa thu ngân (Soft Lock / Optimistic Lock)"]
    US --> AC6["AC-06: Phân lập WebSocket theo Tenant + Branch"]
    US --> AC7["AC-07: Bộ lọc và chuyển đổi khu vực/tầng linh hoạt"]
```

### Chi tiết Given / When / Then:

* **AC-01: Tải sơ đồ bàn và phân nhóm khu vực (Initial Overview Snapshot)**
  * **Given:** Thu ngân/Phục vụ đã đăng nhập vào Web POS thuộc chi nhánh `branch_id` của gian hàng `tenant_id`.
  * **When:** Người dùng mở màn hình Bán hàng / Sơ đồ bàn.
  * **Then:** Hệ thống tải toàn bộ danh sách khu vực (`areas`) và các bàn (`tables`) thuộc chi nhánh đó. Mỗi khu vực hiển thị thứ tự `sort_order`, số bàn trống / tổng số bàn (VD: `Tầng 1 (8/12)`).

* **AC-02: Đồng bộ trạng thái thời gian thực qua WebSocket/STOMP (kích hoạt bởi RestClient)**
  * **Given:** Ứng dụng Web POS kết nối STOMP thành công tới topic `/topic/tenants/{tenantId}/branches/{branchId}/tables`.
  * **When:** Có bất kỳ thao tác đơn hàng nào phát sinh tại `order-service`:
    * Tạo đơn mới $\rightarrow$ `order-service` gọi `RestClient` sang `table-service` báo `OCCUPIED` (Màu Đỏ cam).
    * Bấm in tạm tính $\rightarrow$ `order-service` gọi `RestClient` sang `table-service` báo `BILLING` (Màu Vàng hổ phách).
    * Thanh toán xong hoặc hủy đơn $\rightarrow$ `order-service` gọi `RestClient` sang `table-service` báo `AVAILABLE` (Màu Xanh lá).
  * **Then:** `table-service` cập nhật CSDL `table_db` và bắn STOMP message. Thẻ bàn trên tất cả các máy POS/Tablet trong chi nhánh tự động đổi màu và cập nhật số liệu tức thì (< 150ms) không cần F5.

* **AC-03: Thẻ thông tin bàn đầy đủ thông tin vận hành**
  * **Given:** Bàn đang ở trạng thái `OCCUPIED` hoặc `BILLING`.
  * **Then:** Thẻ bàn hiển thị:
    1. Tên bàn (`table_name`, VD: `Bàn 05`) và số ghế (`capacity`, VD: `4 chỗ`).
    2. Tổng tiền tạm tính (`current_amount`, format VND không có phần lẻ theo NFR-10, VD: `150.000 đ`).
    3. Thời gian ngồi (`occupied_duration`, tính từ `occupied_at` theo phút hoặc định dạng `HH:mm`, VD: `45 phút`). Đồng hồ thời gian nhảy tự động mỗi phút ở client.
    4. Mã đơn hàng đang mở (`order_code`, VD: `HD261028-005`).

* **AC-04: Xử lý Mất kết nối & Tự động phục hồi (Auto-Reconnect & Reconciliation)**
  * **Given:** Thiết bị POS mất mạng Internet/Wi-Fi hoặc server khởi động lại khiến WebSocket disconnect.
  * **Then:**
    1. POS hiển thị thanh cảnh báo / badge màu vàng: *"Mất kết nối máy chủ - Đang thử kết nối lại..."*.
    2. Client tự động kích hoạt retry theo thuật toán Exponential Backoff (1s, 2s, 5s, tối đa 10s).
    3. Khi WebSocket kết nối lại thành công (Badge xanh *"Đã kết nối"*): Client **tự động gọi REST API Snapshot** (`GET /api/v1/tables/overview?branchId=...`) để đồng bộ lại toàn bộ trạng thái sơ đồ bàn, tránh bỏ sót sự kiện diễn ra lúc mất kết nối.

* **AC-05: Chống xung đột khi hai thu ngân cùng thao tác một bàn (Concurrency Control)**
  * **Given:** Thu ngân 1 đang mở popup/màn hình chi tiết để chọn món cho `Bàn 05`.
  * **When:** Thu ngân 2 bấm vào `Bàn 05`.
  * **Then:**
    1. Hệ thống sử dụng cơ chế **Soft-Lock** (phân tán qua Redis với TTL 60s có heartbeat): POS của Thu ngân 2 hiển thị thông báo rõ: *"Bàn 05 đang được thao tác bởi [Nguyễn Thu Ngân - Máy POS 01]"*.
    2. Đồng thời, tại tầng CSDL `table-service`, sử dụng trường `version` (**Optimistic Locking**) để ngăn ngừa xung đột dữ liệu.

* **AC-06: Phân lập WebSocket tuyệt đối theo Tenant + Branch**
  * **Given:** Kênh truyền WebSocket STOMP.
  * **Then:** STOMP Interceptor kiểm tra JWT tại bước Handshake/Connect. Client chỉ được phép Subscribe vào topic `/topic/tenants/{tenantId}/branches/{branchId}/**` đúng với `tenantId` và `branchId` ghi trong Token. Mọi hành vi cố tình subscribe kênh chi nhánh hoặc tenant khác đều bị **REJECT (Disconnect/Error frame)** và ghi audit log.

* **AC-07: Bộ lọc và chuyển đổi tầng/khu vực mượt mà**
  * **When:** Người dùng click vào tab khu vực (VD: `Tầng 1`, `Sân thượng`, `Phòng VIP`, hoặc `Tất cả`).
  * **Then:** Giao diện lọc danh sách bàn tương ứng ngay lập tức mà không làm đứt kết nối WebSocket hoặc mất trạng thái thời gian ngồi của các bàn.

---

## 🗂️ 3. Phân Rã Công Việc Kỹ Thuật (Jira / Linear Subtasks)

| Task Code | Tên công việc (Subtask) | Phân hệ (Module) | Công nghệ / Trọng tâm |
| :---: | :--- | :---: | :--- |
| **TASK-US07-01** | Khởi tạo Microservice `table-service` & Cấu hình Build/Gradle | `table-service` | Java 21, Spring Boot 4.x, PostgreSQL, Flyway, Không cần RabbitMQ |
| **TASK-US07-02** | Viết Flyway Migration `V1__init_table_schema.sql` cho `areas` & `tables` | `table-service` | PostgreSQL 15, Multi-tenant RLS, Constraints, Indexes |
| **TASK-US07-03** | Xây dựng Domain Entities, Repositories & Hibernate Tenant Filter | `table-service`, `common-library` | Spring Data JPA, `BaseBranchEntity`, Soft Delete |
| **TASK-US07-04** | Lập trình REST API Quản lý Sơ đồ bàn (Areas, Tables Overview Snapshot) | `table-service` | Spring MVC, DTOs, MapStruct, OpenAPI 3.0 |
| **TASK-US07-05** | Thiết lập WebSocket STOMP Engine & Security Channel Interceptor | `table-service` | Spring WebSocket, STOMP, SockJS, JWT Authentication |
| **TASK-US07-06** | Xây dựng API Nội bộ & `TableRestClient` trong `order-service` | `table-service`, `order-service` | Spring `RestClient`, `X-Internal-Secret`, `TenantHeaderInterceptor` |
| **TASK-US07-07** | Triển khai cơ chế Table Soft-Lock & Concurrency Guard trên Redis | `table-service` | Spring Data Redis, Distributed Lock, TTL Heartbeat |
| **TASK-US07-08** | Cấu hình Định tuyến API Gateway (REST & WebSocket Proxy) | `api-gateway` | Spring Cloud Gateway WebFlux, WebSocket Upgrade Routing |
| **TASK-US07-09** | Xây dựng Giao diện Sơ đồ bàn Real-time trên Web POS (UI/UX) | Frontend Web POS | Next.js, StompJS/SockJS Client, Zustand, Tailwind CSS, Lucide |
| **TASK-US07-10** | Viết Kiểm thử Tự động: Unit, Integration, WebSocket & Concurrency Test | `table-service` | JUnit 5, Mockito, Testcontainers, Spring Security Test |

---

## 🏗️ 4. Kiến Trúc Luồng Dữ Liệu & Sơ Đồ Hệ Thống (Mô Hình RestClient)

### 4.1. Sơ đồ Kiến trúc Tổng thể

```mermaid
flowchart TB
    subgraph Clients["Thiết bị Bán hàng (Clients)"]
        POS1["🖥️ Web POS 01 (Thu ngân)"]
        POS2["📱 Tablet POS 02 (Phục vụ)"]
    end

    subgraph Gateway["API Gateway (Port 8080)"]
        GW_HTTP["HTTP Reverse Proxy"]
        GW_WS["WebSocket / STOMP Proxy"]
    end

    subgraph TableService["table-service (Port 8085)"]
        TableController["Table & Area Public Controller"]
        InternalTableSync["InternalTableSyncController\n(/internal/v1/tables/sync-status)"]
        TableServiceBean["Table Service Bean"]
        TableWSController["WebSocket Broker / SimpMessagingTemplate"]
        TableLockManager["Table Soft-Lock Manager (Redis)"]
    end

    subgraph OrderService["order-service (Port 8082)"]
        OrderCore["Order Processing Engine"]
        TableRestClient["TableRestClient\n(Spring RestClient)"]
    end

    subgraph Middle["Hạ tầng Lưu trữ & Lock"]
        DB_TABLE[("🗄️ PostgreSQL\ntable_db")]
        REDIS[("⚡ Redis Cache & Lock\n(Port 6379)")]
    end

    POS1 -- "REST: Lấy sơ đồ bàn ban đầu" --> GW_HTTP --> TableController
    POS1 -- "WSS: STOMP Connect & Subscribe" --> GW_WS --> TableWSController
    POS2 -- "WSS: STOMP Connect & Subscribe" --> GW_WS --> TableWSController

    TableController --> TableServiceBean --> DB_TABLE
    TableController --> TableLockManager --> REDIS

    POS1 -- "Gửi đơn hàng Bàn 05" --> GW_HTTP --> OrderCore
    OrderCore -- "Sau khi commit đơn (HTTP Synchronous)" --> TableRestClient
    TableRestClient -- "PUT /internal/v1/tables/{id}/sync-status\n(Header: X-Internal-Secret, X-Tenant-Id)" --> InternalTableSync
    InternalTableSync --> TableServiceBean
    TableServiceBean --> DB_TABLE
    TableServiceBean -- "Push STOMP event" --> TableWSController
    TableWSController -- "/topic/tenants/{t}/branches/{b}/tables" --> GW_WS --> POS1 & POS2
```

---

### 4.2. Sơ đồ Tuần tự Chi tiết (Sequence Diagrams)

#### Sơ đồ 1: Đồng bộ Trạng Thái Bàn Bằng Spring `RestClient` Khi Có Đơn Hàng

```mermaid
sequenceDiagram
    autonumber
    actor Waiter as 🧑‍🍳 Phục vụ (Tablet)
    actor Cashier as 🧑‍💼 Thu ngân (POS)
    participant OrderSvc as 📦 order-service
    participant TableClient as 🔌 TableRestClient (Order Svc)
    participant TableSvc as 🏢 table-service
    participant DB as 🗄️ table_db
    participant WS as 📡 WebSocket STOMP Topic

    Waiter->>OrderSvc: POST /api/v1/orders (Tạo đơn Bàn 05: 2 Trà sữa)
    OrderSvc->>OrderSvc: Lưu Order PENDING vào order_db (Commit thành công)
    
    note over OrderSvc, TableClient: Gọi trực tiếp sang table-service bằng RestClient
    OrderSvc->>TableClient: syncTableStatus(tableId, "OCCUPIED", orderId, code, amount, openedAt)
    TableClient->>TableSvc: PUT /internal/v1/tables/{tableId}/sync-status<br/>Headers: [X-Internal-Secret, X-Tenant-Id, X-Branch-Id]
    
    TableSvc->>TableSvc: InternalAuthFilter xác thực X-Internal-Secret hợp lệ
    TableSvc->>DB: UPDATE tables SET status = 'OCCUPIED', current_order_id = ..., current_amount = 60000, occupied_at = NOW()
    TableSvc->>WS: convertAndSend("/topic/tenants/.../branches/.../tables", TableStatusChangedMessage)
    TableSvc-->>TableClient: HTTP 200 OK
    TableClient-->>OrderSvc: Đồng bộ hoàn tất

    par Đẩy tức thời xuống mọi thiết bị trong chi nhánh (< 100ms)
        WS-->>Cashier: Message {tableId: "05", status: "OCCUPIED", currentAmount: 60000}
        WS-->>Waiter: Message {tableId: "05", status: "OCCUPIED", currentAmount: 60000}
    end
    note over Cashier, Waiter: Bàn 05 trên cả 2 màn hình lập tức chuyển từ Xanh lá sang Đỏ cam!
```

---

#### Sơ đồ 2: Cơ chế Phục hồi khi Mất Kết Nối (Reconnection & Full Snapshot)

```mermaid
sequenceDiagram
    autonumber
    actor Cashier as 🧑‍💼 Thu Ngân
    participant POS as 🖥️ Web POS Client
    participant GW as 🚪 API Gateway
    participant TableSvc as 🏢 table-service

    note over POS, GW: Sự cố rớt mạng Wi-Fi tại quán
    POS->>POS: Bắt sự kiện WebSocket onclose
    POS->>Cashier: Hiển thị Banner: "Mất kết nối máy chủ - Đang kết nối lại..."
    
    loop Thử lại theo Exponential Backoff (1s -> 2s -> 5s)
        POS->>GW: Thử kết nối lại WSS /ws/pos
    end

    GW-->>POS: WSS Re-connected thành công!
    POS->>TableSvc: Re-SUBSCRIBE /topic/tenants/{tenantId}/branches/{branchId}/tables
    POS->>Cashier: Ẩn Banner cảnh báo, hiện Badge xanh: "Đã đồng bộ"

    note over POS, TableSvc: Gọi REST API để kéo toàn bộ trạng thái mới nhất bù đắp
    POS->>GW: GET /api/v1/tables/overview?branchId={branchId}
    GW->>TableSvc: Forward
    TableSvc-->>POS: HTTP 200 OK (Full State Snapshot)
    POS->>POS: Ghi đè vào Zustand Store, cập nhật lại toàn bộ màu sắc, tiền và giờ ngồi
```

---

## 🗄️ 5. Thiết Kế Cơ Sở Dữ Liệu & Flyway Migration (`table-service`)

* Database: `table_db`
* Multi-tenancy: Bắt buộc phân lập `tenant_id` và `branch_id` trên mọi bảng.
* Kích hoạt Row-Level Security (RLS) bảo vệ dữ liệu.
* **Ghi chú:** Do không dùng Message Broker, bảng `processed_events` được loại bỏ hoàn toàn, giúp lược đồ CSDL gọn gàng tối đa.

Tệp migration: [`table-service/src/main/resources/db/migration/V1__init_table_schema.sql`](file:///d:/bf-backend-core/table-service/src/main/resources/db/migration/V1__init_table_schema.sql)

```sql
-- Kích hoạt extension hỗ trợ UUID nếu chưa có
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- ============================================================================
-- 1. BẢNG KHU VỰC / TẦNG (areas) - P1 MVP
-- ============================================================================
CREATE TABLE IF NOT EXISTS areas (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    area_code VARCHAR(30) NOT NULL,
    area_name VARCHAR(100) NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_area_tenant_branch_code UNIQUE (tenant_id, branch_id, area_code)
);

CREATE INDEX IF NOT EXISTS idx_areas_tenant_branch ON areas(tenant_id, branch_id) WHERE is_active = TRUE;

-- ============================================================================
-- 2. BẢNG BÀN ĂN (tables) - P1 MVP
-- tables.status là bản chiếu (read-model snapshot) để POS hiển thị tức thời,
-- được cập nhật trực tiếp qua API nội bộ từ order-service bằng RestClient.
-- ============================================================================
CREATE TABLE IF NOT EXISTS tables (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    area_id UUID NOT NULL REFERENCES areas(id) ON DELETE RESTRICT,
    table_code VARCHAR(30) NOT NULL,
    table_name VARCHAR(100) NOT NULL,
    capacity INT NOT NULL DEFAULT 4 CHECK (capacity >= 1),
    pos_x INT NOT NULL DEFAULT 0,
    pos_y INT NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL DEFAULT 'AVAILABLE' 
        CHECK (status IN ('AVAILABLE', 'OCCUPIED', 'BILLING', 'RESERVED')),
    
    -- Các trường Snapshot phục vụ hiển thị siêu tốc trên thẻ bàn Web POS
    current_order_id UUID,
    current_order_code VARCHAR(50),
    current_amount NUMERIC(14, 0) NOT NULL DEFAULT 0,
    occupied_at TIMESTAMPTZ,
    
    -- Khóa lạc quan chống xung đột đồng thời
    version INT NOT NULL DEFAULT 0,
    
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_table_tenant_branch_code UNIQUE (tenant_id, branch_id, table_code)
);

CREATE INDEX IF NOT EXISTS idx_tables_tenant_branch_area ON tables(tenant_id, branch_id, area_id) WHERE is_active = TRUE;
CREATE INDEX IF NOT EXISTS idx_tables_status ON tables(tenant_id, branch_id, status);

-- ============================================================================
-- 3. BẬT ROW-LEVEL SECURITY (RLS) THEO QUY CHUẨN KIẾN TRÚC QĐ-01
-- ============================================================================
ALTER TABLE areas ENABLE ROW LEVEL SECURITY;
ALTER TABLE areas FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_isolation_areas ON areas;
CREATE POLICY tenant_isolation_areas ON areas
    USING (tenant_id = current_setting('app.tenant_id', true)::uuid);

ALTER TABLE tables ENABLE ROW LEVEL SECURITY;
ALTER TABLE tables FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS tenant_isolation_tables ON tables;
CREATE POLICY tenant_isolation_tables ON tables
    USING (tenant_id = current_setting('app.tenant_id', true)::uuid);
```

---

## 🔌 6. Đặc Tả Chi Tiết API Nội Bộ & Cấu Hình Spring `RestClient`

### 6.1. API Nội Bộ Cập Nhật Trạng Thái Bàn (`table-service`)

* **Endpoint:** `PUT /internal/v1/tables/{id}/sync-status`
* **Xác thực an toàn:** Bắt buộc có Header:
  * `X-Internal-Secret: bf-internal-secret-token-2026` (được thẩm định qua `InternalAuthFilter`)
  * `X-Tenant-Id: <UUID>`
  * `X-Branch-Id: <UUID>`
* **Request Body DTO:**
  ```json
  {
    "status": "OCCUPIED",
    "orderId": "550e8400-e29b-41d4-a716-446655440000",
    "orderCode": "HD261028-005",
    "currentAmount": 150000,
    "occupiedAt": "2026-10-28T16:45:00Z"
  }
  ```
* **Xử lý bên trong `table-service`:**
  1. Cập nhật record trong bảng `tables`.
  2. Bắn ngay STOMP event tới `/topic/tenants/{tenantId}/branches/{branchId}/tables`.
  3. Trả về HTTP 200 OK.

---

### 6.2. Cài Đặt `TableRestClient` Trong `order-service`

Tạo client tương tự chuẩn `CatalogRestClient` hiện có trong dự án:

```java
@Component
@Slf4j
public class TableRestClient implements TableIntegrationClient {

    private final RestClient restClient;

    public TableRestClient(RestClient.Builder restClientBuilder,
                           @Value("${services.table.url:http://localhost:8085}") String tableServiceUrl,
                           @Value("${services.internal-secret:bf-internal-secret-token-2026}") String internalSecret) {
        this.restClient = restClientBuilder
                .baseUrl(tableServiceUrl)
                .defaultHeader("X-Internal-Secret", internalSecret)
                .build();
    }

    @Override
    public void syncTableStatus(UUID tableId, TableSyncRequest request) {
        try {
            restClient.put()
                    .uri("/internal/v1/tables/{id}/sync-status", tableId)
                    .body(request)
                    .retrieve()
                    .toBodilessEntity();
            log.info("[TABLE CLIENT] Synced table {} status to {}", tableId, request.status());
        } catch (Exception ex) {
            log.error("[TABLE CLIENT] Failed to sync table status for {}: {}", tableId, ex.getMessage());
            // Ghi log cảnh báo nhưng không làm đứt luồng commit đơn hàng
        }
    }
}
```

---

## 📡 7. Thiết Kế Kỹ Thuật WebSocket / STOMP & Security

### 7.1. Cấu hình WebSocket STOMP Endpoint
* **Endpoint:** `/ws/pos` với `.withSockJS()`.
* **Broker:** In-memory Simple Broker với prefix `/topic`.
* **Application Prefix:** `/app`.
* **Heartbeat:** `[10000, 10000]` (10s gửi, 10s nhận).

### 7.2. Bảo Mật Kênh STOMP Tuyệt Đối (AC-06)
* Kênh đăng ký trạng thái bàn:
  ```text
  /topic/tenants/{tenantId}/branches/{branchId}/tables
  ```
* `WebSocketAuthChannelInterceptor` kiểm tra:
  * Tại `CONNECT`: Giải mã JWT RSA-256 $\rightarrow$ Lưu `tenantId`, `branchId` vào Session.
  * Tại `SUBSCRIBE`: Khớp URL topic với Session Context $\rightarrow$ **Chặn đứng mọi hành vi đăng ký chéo quán hoặc chéo chi nhánh (Reject & Disconnect)**.

---

## 🔌 8. Đặc Tả Chi Tiết REST APIs Nghiệp Vụ (`table-service`)

| Method | Endpoint | Quyền (PreAuthorize) | Mô tả chức năng |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/areas` | `hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')` | Lấy danh sách khu vực/tầng theo chi nhánh |
| `GET` | `/api/v1/tables/overview` | `hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')` | Lấy toàn bộ sơ đồ bàn (kèm trạng thái, tiền, giờ ngồi) |
| `GET` | `/api/v1/tables/{id}` | `hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')` | Chi tiết 1 bàn |
| `POST` | `/api/v1/tables/{id}/lock` | `hasAnyRole('CASHIER', 'WAITER')` | Giữ bàn tạm thời (Soft-Lock Redis) khi mở form chọn món |
| `DELETE` | `/api/v1/tables/{id}/lock` | `hasAnyRole('CASHIER', 'WAITER')` | Giải phóng Soft-Lock khi đóng form |
| `PATCH` | `/api/v1/tables/{id}/status` | `hasAnyRole('CASHIER', 'WAITER', 'MANAGER')` | Chuyển trạng thái bàn thủ công (Dọn bàn `AVAILABLE`) |
| `PUT` | `/internal/v1/tables/{id}/sync-status` | `Internal Secret Header` | **API nội bộ nhận lệnh từ `order-service` qua RestClient** |

---

## 🎨 9. Thiết Kế Giao Diện Web POS (UI/UX Contract)

### 9.1. Bảng Màu Trạng Thái Bàn F&B Chuẩn

| Trạng thái bàn | Nhãn hiển thị | Màu nền / Viền | Biểu tượng (Icon) | Ý nghĩa nghiệp vụ |
| :--- | :--- | :--- | :--- | :--- |
| `AVAILABLE` | **Trống** | Xanh lá (`bg-emerald-50 text-emerald-700 border-emerald-300`) | `CheckCircle2` | Bàn sẵn sàng đón khách mới |
| `OCCUPIED` | **Có khách** | Đỏ cam (`bg-orange-50 text-orange-700 border-orange-300`) | `Users` | Đang phục vụ, có món đang dùng |
| `BILLING` | **Chờ thanh toán** | Vàng hổ phách (`bg-amber-50 text-amber-800 border-amber-400 animate-pulse`) | `Receipt` | Đã in tạm tính, khách chuẩn bị thanh toán |
| `RESERVED` | **Đã đặt bàn** | Xanh dương (`bg-sky-50 text-sky-700 border-sky-300`) | `CalendarCheck` | Bàn đã có khách hẹn trước |

### 9.2. Chỉ Báo Trạng Thái Kết Nối (Connection Indicator)
* 🟢 **Online:** *"Máy chủ: Kết nối thời gian thực"*
* 🟡 **Reconnecting:** *"Đang kết nối lại... (Lần 2)"*
* 🔴 **Offline:** *"Mất kết nối máy chủ - Bấm để kết nối lại"*

---

## 🚀 10. Kế Hoạch Triển Khai Chi Tiết Theo Từng Phase (Step-by-step Roadmap)

### Phase 1: Khởi Tạo Microservice `table-service` & Hạ Tầng CSDL
* Khai báo `:table-service` trong `settings.gradle`.
* Cấu hình dependencies gọn gàng trong `table-service/build.gradle`:
  - `project(':common-library')`
  - `spring-boot-starter-web`
  - `spring-boot-starter-websocket`
  - `spring-boot-starter-data-jpa`
  - `spring-boot-starter-data-redis` (cho Soft-Lock bàn)
  - `postgresql`, `flyway-core`, `flyway-database-postgresql`
  - `mapstruct`, `lombok`, `springdoc-openapi`
  - *(Không cần thêm bất kỳ thư viện AMQP/RabbitMQ nào!)*
* Tạo file migration `V1__init_table_schema.sql` và chạy migrate `table_db`.

### Phase 2: Domain Entities & Core REST APIs
* Tạo các Entity `Area.java` và `DiningTable.java` (kế thừa `BaseBranchEntity`).
* Tạo `AreaRepository` và `DiningTableRepository` (hỗ trợ Hibernate Filter `@Filter(name = "tenantFilter")`).
* Lập trình DTOs, MapStruct `TableMapper`, `TableServiceImpl`.
* Viết `TableController` và `AreaController` với OpenAPI Swagger docs.

### Phase 3: WebSocket/STOMP Engine & Security Channel Interceptor
* Cấu hình `WebSocketConfig.java` đăng ký `/ws/pos`.
* Cài đặt `WebSocketAuthChannelInterceptor.java` chặn lọc CONNECT & SUBSCRIBE theo `tenantId` và `branchId` (AC-06).
* Viết `TableRealtimePublisher.java` sử dụng `SimpMessagingTemplate` để broadcast tin nhắn.

### Phase 4: API Nội Bộ & Tích Hợp `TableRestClient` Với `order-service`
* Trong `table-service`: Viết `InternalTableSyncController` tại `/internal/v1/tables/{id}/sync-status`.
* Trong `order-service`:
  - Cấu hình `TableRestClient` dùng Spring `RestClient`.
  - Tại các điểm nghiệp vụ (`mở đơn`, `in tạm tính`, `thanh toán xong`, `hủy đơn`): gọi `tableRestClient.syncTableStatus(...)` sau khi commit đơn hàng.

### Phase 5: Soft-Lock Phân Tán Trên Redis (Chống 2 Thu Ngân Mở Trùng Bàn)
* Tạo `TableLockService.java` dùng Redis `setIfAbsent` (`SET table:lock:{tenantId}:{tableId} ... NX EX 60`).
* Cung cấp API `POST /api/v1/tables/{id}/lock` và `DELETE /api/v1/tables/{id}/lock`.

### Phase 6: Cấu Hình API Gateway
* Cập nhật `api-gateway/src/main/resources/application.yml`:
  - Route `/api/v1/tables/**`, `/api/v1/areas/**` $\rightarrow$ `http://localhost:8085`.
  - Route `/ws/pos/**` $\rightarrow$ `ws://localhost:8085` (WebSocket Upgrade).

### Phase 7: Web POS UI Client (Next.js)
* Tạo hook `useTableSocket(branchId)`:
  - Khởi tạo kết nối STOMP.
  - Tự động subscribe topic `/topic/tenants/{t}/branches/{b}/tables`.
  - Tự động gọi REST API Snapshot khi kết nối thành công.
* Dựng giao diện Grid bàn ăn với 4 màu trạng thái, đồng hồ đếm giờ ngồi, và tab lọc theo khu vực.

### Phase 8: Kiểm Thử Toàn Diện
* Unit Test & Integration Test (Testcontainers PostgreSQL & Redis).
* WebSocket Handshake & Interceptor Test.
* RestClient Inter-Service Communication Test (kiểm tra gọi từ `order-service` sang `table-service`).

---

## 🧪 11. Kịch Bản Kiểm Thử Chi Tiết (Test Scenarios)

| Mã Test | Loại kiểm thử | Kịch bản kiểm thử | Kết quả kỳ vọng |
| :--- | :--- | :--- | :--- |
| **TC-01** | Multi-tenant Test | Gọi `GET /api/v1/tables/overview` của Tenant A | Chỉ thấy bàn của Tenant A, không thấy dữ liệu Tenant B |
| **TC-02** | Security Test | Client thử SUBSCRIBE topic chi nhánh khác | Bị từ chối ngay lập tức (Access Denied / Socket Closed) |
| **TC-03** | RestClient Sync Test | `order-service` gọi `PUT /internal/v1/tables/{id}/sync-status` | Bàn trong `table_db` cập nhật `OCCUPIED` và STOMP đẩy xuống client < 100ms |
| **TC-04** | Secret Auth Test | Gọi API nội bộ không có `X-Internal-Secret` | Bị từ chối `401 Unauthorized` |
| **TC-05** | Resilience Test | Rớt mạng client 5 giây rồi bật lại | Client tự reconnect, tự động gọi API Snapshot và đồng bộ lại 100% dữ liệu |
| **TC-06** | Concurrency Test | Hai thu ngân cùng gửi yêu cầu Lock Bàn 01 | Người 1 nhận 200 OK, Người 2 nhận 409 Conflict kèm tên người đang giữ bàn |

---

## ✅ 12. Định Nghĩa Hoàn Thành (Definition of Done - DoD)

1. [ ] Microservice `table-service` khởi tạo thành công, chạy độc lập tại cổng `8085`.
2. [ ] Migration `V1__init_table_schema.sql` thực thi trơn tru, RLS hoạt động chuẩn xác.
3. [ ] API nội bộ `/internal/v1/tables/{id}/sync-status` được bảo vệ bằng `InternalAuthFilter` và hoạt động ổn định.
4. [ ] `order-service` tích hợp `TableRestClient` (Spring `RestClient`), gọi đồng bộ thành công sang `table-service`.
5. [ ] WebSocket STOMP Endpoint `/ws/pos` hoạt động tốt, phân lập topic theo Tenant + Branch (AC-06).
6. [ ] Redis Soft-Lock hoạt động chính xác khi có 2 nhân viên cùng thao tác 1 bàn.
7. [ ] API Gateway cấu hình xong routing cho REST và WebSocket Upgrade.
8. [ ] Bộ test tự động (Unit, Integration, RestClient Mock) đạt tỷ lệ Pass 100%.
