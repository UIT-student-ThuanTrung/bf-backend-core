# KẾ HOẠCH TRIỂN KHAI KỸ THUẬT: US-11 (EP04)
## Cập Nhật Trạng Thái Chế Biến (Mới → Đang Làm → Hoàn Tất) Chỉ Bằng 1 Chạm

> **Mã User Story:** US-11  
> **Epic:** EP04 - Bếp / Bar (KDS)  
> **Nền tảng:** KDS + Web POS  
> **Mức ưu tiên (MoSCoW):** Bắt buộc | **Giai đoạn:** P1 - MVP  
> **Actor:** Nhân viên Bếp / Bar (`KITCHEN`), Thu ngân / Phục vụ (`CASHIER`, `WAITER`, `MANAGER`, `OWNER`)  
> **Service phụ trách:** `kitchen-service` (Port: 8086)  
> **Service liên quan:** `order-service` (Port: 8082), `api-gateway` (Port: 8080)  
> **Cơ sở dữ liệu:** `kitchen_db` (PostgreSQL)  
> **Công nghệ Real-time:** Spring WebSocket + STOMP (SockJS fallback)  
> **Trạng thái:** Sẵn sàng triển khai (Ready for Implementation)

---

## 1. MỤC TIÊU NGHIỆP VỤ & TIÊU CHÍ CHẤP NHẬN (ACCEPTANCE CRITERIA)

### 1.1. Mục tiêu nghiệp vụ
Cho phép **Nhân viên Bếp / Bar (KITCHEN)** trên màn hình KDS cập nhật nhanh trạng thái chế biến của từng món hoặc toàn bộ phiếu chế biến chỉ bằng **1 chạm (One-touch Quick Progression)** qua các trạng thái:
$$\text{Mới (QUEUED)} \longrightarrow \text{Đang làm (IN\_PROGRESS)} \longrightarrow \text{Hoàn tất (DONE)}$$
Hệ thống phát thông báo thời gian thực qua **WebSocket/STOMP** về màn hình Web POS của Thu ngân/Phục vụ để kịp thời trả đồ cho khách. Khi tất cả các món trong đơn hoàn tất, đơn hàng tự động chuyển sang trạng thái **"Sẵn sàng phục vụ" (READY)**.

### 1.2. Tiêu chí chấp nhận (Given / When / Then)
* **Given (Cho trước):** Phiếu chế biến đang hiển thị trong danh sách chờ trên màn hình KDS tại khu vực pha chế/bếp (`prep_area_id`).
* **When (Khi):** Barista / Đầu bếp chạm vào ô món (VD: "Trà sữa Tắc") để chuyển sang "Hoàn tất" (`DONE`).
* **Then (Thì):** 
  1. Trạng thái món được cập nhật an toàn trong CSDL `kitchen_db`.
  2. KDS gửi sự kiện WebSocket về Web POS của Thu ngân/Phục vụ để báo món sẵn sàng phục vụ (kèm cờ âm báo `hasSoundAlert: true`).
  3. Khi tất cả các món trong phiếu/đơn hoàn tất, trạng thái tổng thể của phiếu/đơn tự động chuyển sang **"Sẵn sàng" (`READY`)**.

### 1.3. Tiêu chí bổ sung & Ngoại lệ (Edge Cases)
1. **Hoàn tác (Undo) trong vài giây khi chạm nhầm:**
   - Cung cấp API `POST /api/v1/kitchen/items/{ticketItemId}/undo` cho phép hoàn tác về trạng thái trước đó (ví dụ từ `DONE` quay lại `IN_PROGRESS`, hoặc `IN_PROGRESS` quay lại `QUEUED`) trong khoảng thời gian cho phép (mặc định 30 giây).
   - Bắn sự kiện WebSocket thông báo hoàn tác để giao diện POS và KDS đồng bộ lại.
2. **Đổi màu / Cảnh báo khi phiếu chờ quá ngưỡng thời gian:**
   - Cấu hình ngưỡng cảnh báo `warning_threshold_minutes` (mặc định 15 phút).
   - API trả về trường tính toán động `waitingDurationSeconds`, `isOverdue` để giao diện KDS đổi màu cảnh báo (Xanh lá $\rightarrow$ Vàng cam $\rightarrow$ Đỏ nhấp nháy).
3. **Thu ngân đánh dấu "Đã phục vụ" (`SERVED`):**
   - Thu ngân / Phục vụ tại POS xác nhận trả đồ cho khách bằng API `POST /api/v1/kitchen/items/{ticketItemId}/serve` hoặc `POST /api/v1/kitchen/tickets/{ticketId}/serve`.
   - Cập nhật mốc `served_at = NOW()`, kết thúc vòng đời chế biến của món.
4. **Đơn mang đi (TAKEAWAY):**
   - Khi món hoặc phiếu của đơn mang đi hoàn tất (`DONE`), WebSocket gửi kèm thông tin `orderType = TAKEAWAY`, `queueNo` (số thứ tự lấy đồ) và cờ `callCustomer = true` để POS/KDS phát thông báo gọi số.
5. **Lưu mốc thời gian phục vụ báo cáo & KPI:**
   - Lưu trữ chính xác 4 mốc thời gian:
     - `received_at`: Thời điểm KDS tiếp nhận phiếu từ `order-service`.
     - `started_at`: Thời điểm bắt đầu chế biến (`IN_PROGRESS`).
     - `completed_at`: Thời điểm chế biến xong (`DONE`).
     - `served_at`: Thời điểm phục vụ khách (`SERVED`).
   - Cung cấp dữ liệu tính toán KPI: Thời gian chuẩn bị (`prep_duration`), Thời gian chờ (`waiting_duration`), Tổng thời gian hoàn thành (`lead_time`).

---

## 2. KIẾN TRÚC HỆ THỐNG & LUỒNG DỮ LIỆU (SYSTEM ARCHITECTURE)

### 2.1. Sơ đồ trạng thái chế biến (State Machine)

```mermaid
stateDiagram-v2
    [*] --> QUEUED : Order gửi sang KDS (Nhận phiếu)
    QUEUED --> IN_PROGRESS : 1-Chạm: Bắt đầu làm (started_at)
    IN_PROGRESS --> DONE : 1-Chạm: Làm xong (completed_at)
    QUEUED --> DONE : 1-Chạm: Hoàn tất trực tiếp
    DONE --> IN_PROGRESS : Undo chạm nhầm (trong 30s)
    IN_PROGRESS --> QUEUED : Undo chạm nhầm (trong 30s)
    DONE --> SERVED : Thu ngân/Phục vụ trả đồ (served_at)
    QUEUED --> CANCELLED : Hủy món từ POS
    IN_PROGRESS --> CANCELLED : Hủy món từ POS
    SERVED --> [*] : Đóng vòng đời món
    CANCELLED --> [*]
```

### 2.2. Luồng tương tác liên dịch vụ (Sequence Diagram)

```mermaid
sequenceDiagram
    autonumber
    actor Staff as Barista / Bếp (KITCHEN)
    participant KDS as Màn hình KDS
    participant KS as kitchen-service
    participant DB as kitchen_db
    participant WS as WebSocket Broker (/ws/kitchen)
    actor Cashier as Thu ngân / Phục vụ (POS)

    Note over KS,WS: Tiếp nhận phiếu từ order-service
    Staff->>KDS: Chạm 1 chạm vào món "Trà sữa Tắc"
    KDS->>KS: PATCH /api/v1/kitchen/items/{itemId}/status (targetStatus=DONE)
    KS->>DB: Cập nhật status='DONE', completed_at=NOW()
    KS->>DB: Kiểm tra tất cả món trong ticket -> Ticket 'READY'
    KS->>WS: Gửi STOMP: /topic/tenants/{tenantId}/branches/{branchId}/kitchen
    WS-->>Cashier: Sự kiện ITEM_DONE (kèm âm báo, queueNo nếu mang đi)
    WS-->>KDS: Cập nhật danh sách hiển thị KDS tức thì
    opt Hoàn tác nếu chạm nhầm (trong 30 giây)
        Staff->>KDS: Bấm nút Hoàn tác (Undo)
        KDS->>KS: POST /api/v1/kitchen/items/{itemId}/undo
        KS->>DB: Khôi phục previous_status, xóa completed_at
        KS->>WS: Gửi STOMP: ITEM_UNDO
        WS-->>Cashier: Đồng bộ hoàn tác
    end
    Cashier->>KS: POST /api/v1/kitchen/items/{itemId}/serve (Đã phục vụ)
    KS->>DB: Cập nhật status='SERVED', served_at=NOW()
    KS->>WS: Gửi STOMP: ITEM_SERVED
```

---

## 3. THIẾT KẾ CƠ SỞ DỮ LIỆU (`kitchen_db`)

### 3.1. Sơ đồ thực thể ERD

```mermaid
erDiagram
    prep_areas ||--o{ kitchen_tickets : "tiếp nhận phiếu"
    kitchen_tickets ||--o{ kitchen_ticket_items : "chứa các món"
    kitchen_ticket_items ||--o{ kitchen_status_history : "lịch sử trạng thái & undo"

    kitchen_tickets {
        UUID id PK
        UUID tenant_id
        UUID branch_id
        UUID order_id
        UUID batch_id
        UUID prep_area_id FK
        UUID event_id UK "Idempotency key từ order-service"
        VARCHAR(30) ticket_number
        VARCHAR(20) order_type "DINE_IN / TAKEAWAY"
        UUID table_id
        VARCHAR(50) table_name
        VARCHAR(30) queue_no "Số gọi món mang đi"
        VARCHAR(20) status "QUEUED / IN_PROGRESS / READY / SERVED / CANCELLED"
        INTEGER warning_threshold_minutes
        TIMESTAMP received_at
        TIMESTAMP started_at
        TIMESTAMP completed_at
        TIMESTAMP served_at
        TIMESTAMP created_at
        TIMESTAMP updated_at
    }

    kitchen_ticket_items {
        UUID id PK
        UUID tenant_id
        UUID branch_id
        UUID ticket_id FK
        UUID order_id
        UUID order_item_id
        VARCHAR(150) product_name
        UUID variant_id
        VARCHAR(100) variant_name
        INTEGER quantity
        TEXT options_summary
        JSONB options_json
        VARCHAR(255) note
        VARCHAR(20) status "QUEUED / IN_PROGRESS / DONE / SERVED / CANCELLED"
        VARCHAR(20) previous_status
        TIMESTAMP last_status_changed_at
        TIMESTAMP received_at
        TIMESTAMP started_at
        TIMESTAMP completed_at
        TIMESTAMP served_at
        TIMESTAMP created_at
        TIMESTAMP updated_at
    }

    kitchen_status_history {
        UUID id PK
        UUID tenant_id
        UUID branch_id
        UUID ticket_item_id FK
        VARCHAR(20) from_status
        VARCHAR(20) to_status
        UUID actor_id
        VARCHAR(100) actor_name
        BOOLEAN is_undo
        TIMESTAMP created_at
    }
```

### 3.2. Script Migration: `V2__init_kitchen_tickets_and_items.sql`
- Khởi tạo 3 bảng: `kitchen_tickets`, `kitchen_ticket_items`, `kitchen_status_history`.
- Đảm bảo đầy đủ ràng buộc khóa ngoại, `tenant_id`, `branch_id`, các chỉ mục (Indexes) trên `(tenant_id, branch_id, prep_area_id, status)` và `(tenant_id, branch_id, order_id)`.

---

## 4. THIẾT KẾ API & WEBSOCKET

### 4.1. Nhóm API Màn Hình KDS & POS (`/api/v1/kitchen`)

| Phương thức | Đường dẫn API | Quyền (RBAC) | Mô tả chức năng |
| :---: | :--- | :---: | :--- |
| `GET` | `/api/v1/kitchen/tickets` | `KITCHEN`, `CASHIER`, `MANAGER`, `OWNER` | Lấy danh sách phiếu chờ theo khu vực chế biến (`prepAreaId`) và trạng thái |
| `GET` | `/api/v1/kitchen/tickets/{ticketId}` | `KITCHEN`, `CASHIER`, `MANAGER`, `OWNER` | Chi tiết một phiếu chế biến |
| `PATCH` | `/api/v1/kitchen/items/{ticketItemId}/status` | `KITCHEN`, `MANAGER`, `OWNER` | **Cập nhật trạng thái 1 chạm** (Mới $\rightarrow$ Đang làm $\rightarrow$ Hoàn tất) |
| `POST` | `/api/v1/kitchen/items/{ticketItemId}/undo` | `KITCHEN`, `MANAGER`, `OWNER` | **Hoàn tác (Undo)** trạng thái vừa chạm nhầm trong vài giây |
| `POST` | `/api/v1/kitchen/items/{ticketItemId}/serve` | `CASHIER`, `WAITER`, `MANAGER`, `OWNER` | Thu ngân/Phục vụ đánh dấu **Đã phục vụ** |
| `POST` | `/api/v1/kitchen/tickets/{ticketId}/serve` | `CASHIER`, `WAITER`, `MANAGER`, `OWNER` | Đánh dấu phục vụ toàn bộ món của phiếu |
| `GET` | `/api/v1/kitchen/metrics/summary` | `KITCHEN`, `MANAGER`, `OWNER` | Thống kê số lượng phiếu, thời gian chờ trung bình |

### 4.2. Nhóm API Nội Bộ Tiếp Nhận Phiếu Từ `order-service` (`/internal/v1/kitchen`)

| Phương thức | Đường dẫn API | Header bảo mật | Mô tả chức năng |
| :---: | :--- | :---: | :--- |
| `POST` | `/internal/v1/kitchen/receive` | `X-Internal-Secret`, `X-Tenant-Id`, `X-Branch-Id` | Tiếp nhận phiếu cho đơn tại bàn (`DINE_IN`), lưu vé và đẩy WebSocket |
| `POST` | `/internal/v1/kitchen/receive-takeaway` | `X-Internal-Secret`, `X-Tenant-Id`, `X-Branch-Id` | Tiếp nhận phiếu cho đơn mang đi (`TAKEAWAY`) kèm `queueNo` |

### 4.3. Thiết kế WebSocket STOMP
- **Endpoint kết nối:** `/ws/kitchen` (hỗ trợ SockJS fallback và Pure WebSocket).
- **Topic đăng ký:**
  - `/topic/tenants/{tenantId}/branches/{branchId}/kitchen`: Kênh chung cho toàn bộ chi nhánh (Web POS và KDS).
  - `/topic/tenants/{tenantId}/branches/{branchId}/prep-areas/{prepAreaId}`: Kênh riêng cho từng trạm KDS (Bar, Bếp nóng...).
- **Cấu trúc sự kiện Real-time (Event Payload):**
  - `eventType`: `ITEM_STATUS_CHANGED`, `ITEM_UNDO`, `TICKET_READY`, `ORDER_READY`, `ITEM_SERVED`, `NEW_TICKET`.
  - `orderId`, `ticketId`, `ticketItemId`, `orderItemId`, `productName`, `quantity`.
  - `status`, `previousStatus`, `orderType`, `tableName`, `queueNo`.
  - `hasSoundAlert`: `true` khi món hoặc phiếu chuyển sang `DONE` / `READY`.
  - `callCustomer`: `true` đối với đơn `TAKEAWAY` khi hoàn tất để gọi số.
  - `occurredAt`: Thời điểm phát sinh sự kiện.

---

## 5. KẾ HOẠCH TRIỂN KHAI THEO TỪNG GIAI ĐOẠN (IMPLEMENTATION PHASES)

### Phase 1: Mở rộng Hạ Tầng & CSDL (Infrastructure & Database Migration)
* Bổ sung dependency `spring-boot-starter-websocket` vào `kitchen-service/build.gradle`.
* Tạo Flyway migration `V2__init_kitchen_tickets_and_items.sql` trong `kitchen-service`.
* Cấu hình route WebSocket `/ws/kitchen/**` trong `api-gateway/src/main/resources/application.yml` và `GatewayRoutesConfig.java`.

### Phase 2: Domain Entities & Repositories
* Tạo Enums: `KitchenTicketStatus`, `KitchenItemStatus`.
* Tạo JPA Entities kế thừa `BaseBranchEntity`:
  - `KitchenTicket`: Quản lý phiếu chế biến, thời gian, trạng thái tổng thể.
  - `KitchenTicketItem`: Quản lý từng món, mốc `received_at`, `started_at`, `completed_at`, `served_at`, `previous_status`.
  - `KitchenStatusHistory`: Lưu vết lịch sử chuyển đổi và cờ `is_undo`.
* Tạo Repositories với multi-tenant Hibernate filters.

### Phase 3: WebSocket STOMP Configuration & Event Broadcaster
* Tạo `KitchenWebSocketConfig`: cấu hình `/ws/kitchen`, broker `/topic`.
* Tạo `KitchenWebSocketAuthChannelInterceptor`: xác thực JWT, ngăn chặn nghe lén chéo Tenant/Branch.
* Tạo `KitchenEventPublisher`: service bắn STOMP message tự động khi trạng thái thay đổi.

### Phase 4: KDS Ticket Ingestion (Tiếp nhận phiếu từ `order-service`)
* Triển khai Controller nội bộ `/internal/v1/kitchen/receive` và `/internal/v1/kitchen/receive-takeaway`.
* Xử lý Idempotency bằng `eventId`: Tránh trùng lặp khi `order-service` gửi lại (outbox retry).
* Tự động gán mã phiếu (`ticket_number`), lưu các dòng món và broadcast sự kiện `NEW_TICKET`.

### Phase 5: One-touch Status Progression, Undo & Serve APIs
* Triển khai `KitchenTicketService`:
  - `transitionItemStatus`: Tiến triển trạng thái 1 chạm (`QUEUED` $\rightarrow$ `IN_PROGRESS` $\rightarrow$ `DONE`). Cập nhật `started_at`, `completed_at`.
  - Kiểm tra điều kiện hoàn tất toàn bộ vé: Khi tất cả các món `DONE`, ticket tự động đổi sang `READY` và gửi sự kiện kèm âm báo `hasSoundAlert = true`.
  - `undoItemStatus`: Hoàn tác trong khoảng thời gian cho phép (30 giây), khôi phục `previous_status`, xóa mốc hoàn tất tương ứng.
  - `serveItem` / `serveTicket`: Thu ngân đánh dấu đã phục vụ (`SERVED`), ghi nhận `served_at`.
  - Tính toán thời gian chờ và cờ cảnh báo quá hạn (`isOverdue`, `waitingDurationSeconds`).
* Triển khai `KitchenTicketController` đầy đủ OpenAPI 3.0 annotations và RBAC (`ROLE_KITCHEN`, `ROLE_CASHIER`, `ROLE_MANAGER`, `ROLE_OWNER`).

### Phase 6: Automated Integration Tests & Verification
* Viết Integration Test bao phủ toàn diện:
  - Tiếp nhận phiếu và kiểm tra Idempotency.
  - Tiến triển trạng thái 1 chạm (`QUEUED` $\rightarrow$ `IN_PROGRESS` $\rightarrow$ `DONE`).
  - Kiểm tra hoàn tác (Undo) thành công và chặn hoàn tác khi quá hạn.
  - Thu ngân đánh dấu `SERVED`.
  - Kiểm tra tính toán cờ cảnh báo quá ngưỡng thời gian.
  - Xác thực phân quyền RBAC và phân lập dữ liệu đa chi nhánh/đa tenant.

---

## 6. PHÂN CHIA SUBTASKS & TIẾN ĐỘ THỰC HIỆN

| Mã Task | Phân việc cụ thể | File tác động chính | Trạng thái |
| :---: | :--- | :--- | :---: |
| **TASK-11-01** | Cấu hình WebSocket dependency & Gateway route | `kitchen-service/build.gradle`, `api-gateway/application.yml` | ⏳ Đang làm |
| **TASK-11-02** | Viết Flyway Migration `V2` khởi tạo bảng | `db/migration/V2__init_kitchen_tickets_and_items.sql` | ⏳ Đang làm |
| **TASK-11-03** | Khởi tạo Domain Entities, Enums & Repositories | `com.bf.kitchen.entity.*`, `repository.*` | ⏳ Đang làm |
| **TASK-11-04** | Thiết lập WebSocket STOMP & Security Interceptor | `com.bf.kitchen.websocket.*` | ⏳ Đang làm |
| **TASK-11-05** | API Ingestion nội bộ nhận phiếu từ `order-service` | `com.bf.kitchen.internal.*` | ⏳ Đang làm |
| **TASK-11-06** | Service & Controller: 1-Chạm, Undo, Serve, Cảnh báo | `com.bf.kitchen.service.*`, `controller.*` | ⏳ Đang làm |
| **TASK-11-07** | Viết Integration Tests kiểm thử luồng US-11 | `src/test/java/com/bf/kitchen/service/KitchenTicketIntegrationTest.java` | ⏳ Đang làm |
