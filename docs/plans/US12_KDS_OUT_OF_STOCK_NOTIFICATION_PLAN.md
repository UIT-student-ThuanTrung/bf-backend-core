# KẾ HOẠCH TRIỂN KHAI KỸ THUẬT: US-12 (EP04)
## Báo Tạm Hết Món Ngay Từ Màn Hình KDS & Khóa Món Real-Time Trên Web POS

> **Mã User Story:** US-12  
> **Epic:** `EP04 - Bếp / Bar (KDS)`  
> **Nền tảng:** `KDS (Kitchen Display System) + Web POS + QR Code`  
> **Mức độ ưu tiên (MoSCoW):** `Nên có (Should Have) | Giai đoạn: P1 - MVP`  
> **Vai trò (Actor):** Nhân viên Bếp / Bar (`KITCHEN`), Quản lý (`MANAGER`), Chủ cửa hàng (`OWNER`)  
> **Services phụ trách:** `kitchen-service` (Port: 8086), `catalog-service` (Port: 8081), `order-service` (Port: 8082), `api-gateway` (Port: 8080)  
> **Cơ sở dữ liệu:** `catalog_db` (PostgreSQL), `kitchen_db` (PostgreSQL), `order_db` (PostgreSQL)  
> **Quyết định kiến trúc liên quan:**
> - **QĐ-04:** Chính sách tồn kho âm (Cho phép xuất bán âm kho nếu chưa kiểm kê kịp; nhưng khi Bếp/Bar chủ động báo hết trên KDS thì lập tức khóa bán tại POS để tránh nhận đơn).
> - **QĐ-05:** Thiết kế dữ liệu có `branch_id` ngay từ P1 (Trạng thái hết món phân lập độc lập theo từng chi nhánh).
> - **QĐ-11:** Một vai trò `KITCHEN` dùng chung cho cả Bếp và Bar; trạm chế biến do thiết bị KDS lựa chọn quyết định.

---

## 1. MỤC TIÊU & TIÊU CHÍ CHẤP NHẬN (ACCEPTANCE CRITERIA)

### 1.1. Mục tiêu nghiệp vụ
Cho phép Barista (tại quầy Bar) hoặc Đầu bếp (tại Bếp) khi phát hiện hết nguyên liệu đột xuất hoặc sự cố thiết bị pha chế/chế biến có thể thực hiện thao tác nhanh (nhấn giữ món hoặc chọn từ menu KDS) để **báo tạm ngưng phục vụ món ăn ngay trên màn hình KDS**.  
Hệ thống sẽ:
1. Cập nhật trạng thái tạm ngưng cho món ăn **riêng trong chi nhánh hiện tại**.
2. Đẩy thông báo thời gian thực (WebSocket STOMP < 150ms) tới tất cả các máy Web POS và trang QR tự gọi món trong chi nhánh để tự động khóa món (không cho nhận thêm order mới).
3. Cảnh báo trực quan ngay lập tức cho thu ngân nếu món đó **đang nằm trong các đơn hàng nháp (chưa gửi bếp)**.
4. Cho phép mở lại phục vụ bằng thao tác thủ công hoặc **tự động mở lại khi sang ngày mới / ca mới** theo cấu hình.
5. Ghi vết kiểm toán (Audit Log) đầy đủ: ai bấm, thời điểm, lý do tạm ngưng/mở lại.

---

### 1.2. Tiêu chí chấp nhận chi tiết (Given / When / Then)

```mermaid
flowchart TD
    US["US-12: Báo Tạm Hết Món Trên KDS"] --> AC1["AC-01: Barista thao tác báo tạm ngưng trên KDS"]
    US --> AC2["AC-02: Khóa món phân lập theo Chi nhánh (QĐ-05)"]
    US --> AC3["AC-03: Đồng bộ Real-time xuống Web POS / QR (<150ms)"]
    US --> AC4["AC-04: Cảnh báo đơn nháp chưa gửi bếp cho Thu ngân"]
    US --> AC5["AC-05: Mở lại món (Thủ công hoặc Tự động sang ngày/ca mới)"]
    US --> AC6["AC-06: Ghi nhật ký kiểm toán (Audit Log)"]
    US --> AC7["AC-07: (P2) Tự động tạm ngưng theo định lượng tồn kho (QĐ-04)"]
```

#### AC-01: Thao tác báo tạm ngưng trên KDS
* **Given (Cho trước):** Barista/Đầu bếp đã đăng nhập vào thiết bị KDS với vai trò `KITCHEN` và đã chọn khu vực chế biến phụ trách (theo QĐ-11).
* **When (Khi):** Nguyên liệu làm món (ví dụ: "Cà phê Trứng") vừa hết:
  1. Barista nhấn giữ vào thẻ món "Cà phê Trứng" trên KDS (hoặc mở menu "Quản lý món trạm").
  2. Chọn hành động: **"Tạm ngưng phục vụ"**.
  3. Chọn lý do: `OUT_OF_STOCK` (Hết nguyên liệu), `EQUIPMENT` (Hỏng thiết bị), `OVERLOAD` (Quá tải), hoặc `OTHER` (Khác); nhập lý do chi tiết (ví dụ: "Hết trứng gà").
  4. Chọn chính sách tự mở lại: Tự mở lại khi sang ngày mới (`autoResumeOnNewDay = true`) hoặc chỉ mở lại thủ công.
* **Then (Thì):** Hệ thống ghi nhận trạng thái tạm ngưng thành công, hiển thị badge "Tạm ngưng" trên KDS.

#### AC-02: Phân lập phạm vi chi nhánh (Branch Isolation - QĐ-05)
* **Given:** Quán vận hành chuỗi nhiều chi nhánh (CN Quận 1, CN Quận 3) chung một thực đơn (`tenant_id`).
* **When:** Chi nhánh Quận 1 báo hết món "Cà phê Trứng".
* **Then:** Món "Cà phê Trứng" chỉ bị khóa tại Chi nhánh Quận 1. Chi nhánh Quận 3 vẫn bán bình thường.

#### AC-03: Đồng bộ thời gian thực xuống Web POS và QR Code (< 150ms)
* **Given:** Các thiết bị Web POS và trang khách tự order QR của chi nhánh đang kết nối WebSocket.
* **When:** KDS kích hoạt tạm ngưng món thành công.
* **Then:**
  1. Sự kiện WebSocket STOMP `DISH_AVAILABILITY_CHANGED` được gửi tới topic `/topic/tenants/{tenantId}/branches/{branchId}/dishes`.
  2. Toàn bộ màn hình Web POS đổi trạng thái món sang "Tạm hết" (Badge màu cam, vô hiệu hóa nút thêm vào giỏ).
  3. Khách quét mã QR trên bàn thấy món hiển thị nhãn "Hết hàng" và không thể thêm vào giỏ.

#### AC-04: Cảnh báo đơn hàng đang soạn (Draft Items) chưa gửi bếp
* **Given:** Thu ngân tại quầy đang tạo đơn cho khách (đơn ở trạng thái `DRAFT` hoặc giỏ hàng nháp) có chứa món "Cà phê Trứng" nhưng **chưa bấm Gửi Bếp**.
* **When:** KDS kích hoạt tạm ngưng món "Cà phê Trứng".
* **Then:**
  1. Web POS hiển thị Toast/Cảnh báo tức thì: *"Món [Cà phê Trứng] vừa được Bếp/Bar báo tạm hết! Vui lòng thông báo lại cho khách"*.
  2. Nếu thu ngân cố tình bấm "Gửi Bếp", backend `order-service` kiểm tra tính khả dụng của món và từ chối xử lý, ném mã lỗi `DISH_TEMPORARILY_OUT_OF_STOCK`.

#### AC-05: Mở lại phục vụ (Manual & Auto Resume)
* **Thủ công:** Barista thao tác trên KDS (hoặc Quản lý thao tác trên Web Admin / POS) bấm "Mở lại phục vụ" $\rightarrow$ Hệ thống cập nhật `is_available = true` và phát WebSocket mở khóa món trên POS ngay lập tức.
* **Tự động sang ngày mới / ca mới:** Khi sang ngày mới (`00:00:00` theo múi giờ chi nhánh) hoặc khi mở ca làm việc mới (US-51), hệ thống tự động quét và kích hoạt lại các món có cấu hình tự mở, gửi thông báo cập nhật về POS.

#### AC-06: Ghi nhật ký kiểm toán (Audit Logging)
* Mọi thao tác tạm ngưng hoặc mở lại đều ghi vào bảng lịch sử `product_availability_logs` gồm: `user_id`, `branch_id`, `product_id`, `action`, `reason`, `reason_detail`, `created_at`.

#### AC-07: (P2) Tự động tạm ngưng khi tồn kho nguyên liệu không đủ (QĐ-04)
* Theo **QĐ-04**, hệ thống mặc định cho phép xuất âm kho khi bán hàng để tránh gián đoạn dịch vụ.
* Với tính năng P2: Nếu gian hàng bật cấu hình `inventory.auto_suspend_on_stockout = true`, khi tồn kho nguyên liệu cấu thành món (theo công thức `recipe-service`) chạm mức 0, hệ thống tự động phát trigger tạm ngưng món và thông báo cho KDS & POS.

---

## 2. THIẾT KẾ KIẾN TRÚC & LUỒNG DỮ LIỆU (SEQUENCE & FLOW)

### 2.1. Sơ đồ luồng tương tác giữa các Service (Sequence Diagram)

```mermaid
sequenceDiagram
    autonumber
    actor Barista as Barista (KDS)
    participant KDS_UI as KDS Frontend
    participant KitchenSvc as kitchen-service:8086
    participant CatalogSvc as catalog-service:8081
    participant OrderSvc as order-service:8082
    participant WS as WebSocket Broker
    actor Cashier as Thu ngân (Web POS)

    Barista->>KDS_UI: Nhấn giữ món "Cà phê Trứng" -> Chọn "Tạm ngưng phục vụ"
    KDS_UI->>KitchenSvc: POST /api/v1/kitchen/dishes/{productId}/out-of-stock (reason, autoResume)
    
    rect rgb(240, 248, 255)
        note over KitchenSvc,CatalogSvc: Đồng bộ trạng thái Availability theo Chi nhánh
        KitchenSvc->>CatalogSvc: PUT /internal/v1/catalog/products/{productId}/branch-availability (isAvailable=false, reason, branchId)
        CatalogSvc->>CatalogSvc: Lưu product_branch_settings & ghi product_availability_logs
        CatalogSvc-->>KitchenSvc: 200 OK (updated)
    end

    rect rgb(255, 245, 238)
        note over KitchenSvc,OrderSvc: Kiểm tra đơn nháp chưa gửi bếp
        KitchenSvc->>OrderSvc: GET /internal/v1/orders/draft-items-check?productId={productId}&branchId={branchId}
        OrderSvc-->>KitchenSvc: 200 OK (draftOrders: [ {orderId, tableLabel, cashierName} ])
    end

    rect rgb(240, 255, 240)
        note over KitchenSvc,WS: Bắn thông báo Real-time (<150ms)
        KitchenSvc->>WS: Broadcast DISH_AVAILABILITY_CHANGED to /topic/tenants/{tenantId}/branches/{branchId}/dishes
        WS-->>Cashier: Web POS nhận sự kiện: Khóa món trên menu & Cảnh báo đơn nháp
    end

    KitchenSvc-->>KDS_UI: 200 OK (Badge "Tạm hết", affectedDraftOrdersCount=1)
    KDS_UI-->>Barista: Hiển thị trạng thái đã tạm ngưng thành công
```

---

## 3. THIẾT KẾ CƠ SỞ DỮ LIỆU

Theo đặc tả chuẩn kiến trúc **Microservices SaaS F&B v5** (Mục 5.4.8 trang 20):
- Menu món (`products`) là dữ liệu dùng chung cấp tenant.
- Trạng thái kinh doanh / tạm hết món theo chi nhánh được lưu tại bảng ghi đè: `product_branch_settings` trong `db_catalog`.

### 3.1. Sơ đồ thực thể ERD

```mermaid
erDiagram
    products ||--o{ product_branch_settings : "cấu hình trạng thái chi nhánh"
    products ||--o{ product_availability_logs : "lịch sử thay đổi trạng thái"

    product_branch_settings {
        UUID id PK
        UUID tenant_id
        UUID branch_id
        UUID product_id FK
        BOOLEAN is_available
        VARCHAR(60) unavailable_reason
        VARCHAR(255) reason_detail
        TIMESTAMPTZ available_again_at
        UUID updated_by
        TIMESTAMPTZ created_at
        TIMESTAMPTZ updated_at
    }

    product_availability_logs {
        UUID id PK
        UUID tenant_id
        UUID branch_id
        UUID product_id FK
        VARCHAR(30) action
        VARCHAR(60) reason
        VARCHAR(255) reason_detail
        UUID actor_id
        TIMESTAMPTZ created_at
    }
```

### 3.2. Chi tiết Script Migration Flyway

#### File `catalog-service/src/main/resources/db/migration/V4__product_branch_settings.sql`:

```sql
-- V4: Bảng cấu hình trạng thái món theo từng chi nhánh (US-12, Mục 5.4.8 DB v5)
CREATE TABLE IF NOT EXISTS product_branch_settings (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    product_id UUID NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    is_available BOOLEAN NOT NULL DEFAULT TRUE,
    unavailable_reason VARCHAR(60), -- OUT_OF_STOCK, EQUIPMENT, OVERLOAD, OTHER
    reason_detail VARCHAR(255),
    available_again_at TIMESTAMPTZ,
    updated_by UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_product_branch UNIQUE (tenant_id, branch_id, product_id)
);

CREATE INDEX IF NOT EXISTS idx_product_branch_lookup 
    ON product_branch_settings (tenant_id, branch_id, product_id);

CREATE INDEX IF NOT EXISTS idx_product_branch_unavailable 
    ON product_branch_settings (tenant_id, branch_id, is_available) 
    WHERE is_available = FALSE;

-- Bảng nhật ký thay đổi trạng thái món ăn (Audit Log)
CREATE TABLE IF NOT EXISTS product_availability_logs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    branch_id UUID NOT NULL,
    product_id UUID NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    action VARCHAR(30) NOT NULL, -- MARK_UNAVAILABLE, RESUME_MANUAL, RESUME_AUTO_SCHEDULE, RESUME_NEW_SHIFT
    reason VARCHAR(60),
    reason_detail VARCHAR(255),
    actor_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_prod_avail_logs_search 
    ON product_availability_logs (tenant_id, branch_id, product_id, created_at DESC);
```

---

## 4. THIẾT KẾ RESTful APIs & WEBSOCKET CONTRACTS

### 4.1. API Dành Cho KDS & Màn Hình Bếp/Bar (`kitchen-service`)

| Phương thức | Đường dẫn API | Quyền (Role) | Mô tả |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/kitchen/dishes/{productId}/out-of-stock` | `KITCHEN`, `MANAGER`, `OWNER` | Báo tạm hết món từ màn hình KDS, chỉ định lý do và tùy chọn tự mở lại |
| `POST` | `/api/v1/kitchen/dishes/{productId}/resume` | `KITCHEN`, `MANAGER`, `OWNER` | Mở lại phục vụ món ăn thủ công từ KDS |
| `GET` | `/api/v1/kitchen/prep-areas/{prepAreaId}/dishes-status` | `KITCHEN`, `MANAGER`, `OWNER` | Lấy danh sách các món thuộc trạm chế biến kèm trạng thái khả dụng |
| `GET` | `/api/v1/kitchen/dishes/unavailable` | `KITCHEN`, `MANAGER`, `OWNER` | Danh sách tất cả các món đang tạm hết trong chi nhánh |

#### DTO Request: `MarkDishOutOfStockRequest.java`
```java
public record MarkDishOutOfStockRequest(
    @NotNull(message = "Reason is required")
    UnavailableReason reason, // OUT_OF_STOCK, EQUIPMENT, OVERLOAD, OTHER
    
    @Size(max = 255, message = "Reason detail must not exceed 255 characters")
    String reasonDetail,
    
    boolean autoResumeOnNewDay, // Tự động mở lại khi sang ngày mới (mặc định true)
    
    Instant customResumeTime // Thời điểm mở lại tùy chỉnh (nếu có)
) {}
```

#### DTO Response: `DishAvailabilityResponse.java`
```java
public record DishAvailabilityResponse(
    UUID productId,
    String productName,
    UUID branchId,
    boolean isAvailable,
    String unavailableReason,
    String reasonDetail,
    Instant availableAgainAt,
    UUID updatedBy,
    Instant updatedAt,
    int affectedDraftOrdersCount // Số lượng đơn nháp đang chứa món này chưa gửi bếp
) {}
```

---

### 4.2. API Dành Cho Quản Lý Thực Đơn & POS (`catalog-service`)

| Phương thức | Đường dẫn API | Quyền / Xác thực | Mô tả |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/products?branchId={branchId}` | Public / Authenticated | Lấy danh mục thực đơn kèm thông tin availability theo chi nhánh |
| `PATCH` | `/api/v1/products/{productId}/branch-availability` | `OWNER`, `MANAGER`, `CASHIER`, `KITCHEN` | Đổi trạng thái khả dụng của món theo chi nhánh |
| `GET` | `/api/v1/products/{productId}/availability-logs` | `OWNER`, `MANAGER` | Xem lịch sử các lần báo hết/mở lại của món ăn |
| `PUT` | `/internal/v1/catalog/products/{productId}/branch-availability` | `X-Internal-Secret` | API nội bộ cho `kitchen-service` cập nhật trạng thái chi nhánh |
| `POST` | `/internal/v1/catalog/products/batch-availability-check` | `X-Internal-Secret` | API nội bộ cho `order-service` kiểm tra danh sách món trước khi gửi bếp |

---

### 4.3. API Nội Bộ Kiểm Tra Đơn Nháp (`order-service`)

| Phương thức | Đường dẫn API | Xác thực | Mô tả |
| :--- | :--- | :--- | :--- |
| `GET` | `/internal/v1/orders/draft-items-check?productId={productId}` | `X-Internal-Secret` | Trả về danh sách các đơn hàng ở trạng thái `DRAFT` chứa món bị khóa |

#### Response DTO: `DraftOrdersCheckResponse.java`
```java
public record DraftOrdersCheckResponse(
    UUID productId,
    int totalDraftOrders,
    List<DraftOrderSummary> draftOrders
) {
    public record DraftOrderSummary(
        UUID orderId,
        String orderCode,
        UUID tableId,
        String tableLabel, // VD: "Bàn 05"
        int quantity,
        UUID createdBy
    ) {}
}
```

---

### 4.4. Kênh WebSocket STOMP Thời Gian Thực

* **STOMP Endpoint:** `/ws/pos` (qua Gateway route `/ws/pos/**` hoặc `/ws/kitchen/**`).
* **Topic Đăng Ký (Subscription Topic):**  
  `/topic/tenants/{tenantId}/branches/{branchId}/dishes`
* **Payload Tin Nhắn (Event Message):**
```json
{
  "eventType": "DISH_AVAILABILITY_CHANGED",
  "tenantId": "d3b07384-d113-4f96-857e-63f6848982a1",
  "branchId": "c4a01234-5678-4321-8765-abcdef123456",
  "productId": "e1f2a3b4-5678-90ab-cdef-1234567890ab",
  "productName": "Cà phê Trứng",
  "isAvailable": false,
  "unavailableReason": "OUT_OF_STOCK",
  "reasonDetail": "Hết trứng gà tươi",
  "availableAgainAt": "2026-11-17T00:00:00Z",
  "updatedBy": "b2c3d4e5-f6a7-b8c9-d0e1-234567890abc",
  "timestamp": "2026-11-16T15:52:00Z"
}
```

---

## 5. KẾ HOẠCH TRIỂN KHAI THEO TỪNG PHASE

```mermaid
flowchart TD
    P1["Phase 1: DB Migration (product_branch_settings & logs)"] --> P2["Phase 2: Domain Entities & Repositories (catalog-service)"]
    P2 --> P3["Phase 3: Service Logic & Internal API (catalog-service)"]
    P3 --> P4["Phase 4: KDS Controller & WebSocket Broadcast (kitchen-service)"]
    P4 --> P5["Phase 5: Kiểm tra giỏ hàng nháp & Chặn gửi bếp (order-service)"]
    P5 --> P6["Phase 6: Cơ chế Tự Động Mở Lại Khi Sang Ngày / Ca Mới (Scheduler)"]
    P6 --> P7["Phase 7: Kiểm thử tự động (Unit & Integration Tests) & Nghiệm thu DoD"]
```

### Phase 1: Cơ Sở Dữ Liệu Flyway Migration
* **Mục tiêu:** Tạo bảng `product_branch_settings` và `product_availability_logs` trong `catalog_db`.
* **Công việc cụ thể:**
  1. Viết script `V4__product_branch_settings.sql` trong `catalog-service/src/main/resources/db/migration/`.
  2. Khai báo các index tối ưu tra cứu trạng thái: `idx_product_branch_lookup` và `idx_product_branch_unavailable`.
  3. Kiểm tra tương thích với cấu trúc đa tenant và lệnh kích hoạt Row-Level Security (RLS).

### Phase 2: Domain Entities, Repositories & DTOs
* **Mục tiêu:** Cài đặt các thực thể nghiệp vụ trong `catalog-service`.
* **Công việc cụ thể:**
  1. Tạo entity `ProductBranchSetting.java` kế thừa `BaseTenantEntity` (chứa `branchId`, `productId`, `isAvailable`, `unavailableReason`, `reasonDetail`, `availableAgainAt`, `updatedBy`).
  2. Tạo entity `ProductAvailabilityLog.java` ghi nhật ký.
  3. Tạo repository `ProductBranchSettingRepository.java`:
     - `findByTenantIdAndBranchIdAndProductId(tenantId, branchId, productId)`
     - `findByTenantIdAndBranchIdAndIsAvailableFalse(tenantId, branchId)`
     - `findByIsAvailableFalseAndAvailableAgainAtBefore(timestamp)`
  4. Tạo repository `ProductAvailabilityLogRepository.java`.
  5. Định nghĩa DTOs request/response: `UpdateBranchAvailabilityRequest`, `BranchAvailabilityResponse`.

### Phase 3: Service Logic Quản Lý Trạng Thái Món & Internal API
* **Mục tiêu:** Cung cấp logic cập nhật và tra cứu trạng thái món theo chi nhánh trong `catalog-service`.
* **Công việc cụ thể:**
  1. Bổ sung phương thức `updateBranchAvailability(...)` trong `ProductService`:
     - Tạo mới hoặc cập nhật bản ghi trong `product_branch_settings`.
     - Ghi nhận 1 bản ghi vào `product_availability_logs`.
  2. Cập nhật `GET /api/v1/products`:
     - Nếu có tham số `branchId`, kết hợp dữ liệu bảng `product_branch_settings` để trả về cờ `isAvailable` (mặc định `true` nếu chưa có bản ghi ghi đè).
  3. Tạo `InternalCatalogController` với endpoint:
     - `PUT /internal/v1/catalog/products/{productId}/branch-availability`
     - `POST /internal/v1/catalog/products/batch-availability-check` (nhận danh sách `productIds` và `branchId`, trả về các món bị khóa).

### Phase 4: KDS Controller & WebSocket Real-Time Broadcast
* **Mục tiêu:** Cung cấp API trực tiếp cho KDS trên `kitchen-service` và phát tin nhắn WebSocket STOMP tức thời.
* **Công việc cụ thể:**
  1. Cấu hình WebSocket STOMP trong `kitchen-service`:
     - Endpoint `/ws/kitchen` (đã có route 14 sẵn trong API Gateway).
     - SimpleBroker `/topic`.
  2. Tạo `KdsDishAvailabilityController` trong `kitchen-service`:
     - `POST /api/v1/kitchen/dishes/{productId}/out-of-stock` (Role `KITCHEN`, `MANAGER`, `OWNER`).
     - `POST /api/v1/kitchen/dishes/{productId}/resume`.
     - `GET /api/v1/kitchen/prep-areas/{prepAreaId}/dishes-status`.
  3. Tạo `KitchenRealtimePublisher.java`:
     - Broadcast sự kiện `DISH_AVAILABILITY_CHANGED` tới `/topic/tenants/{tenantId}/branches/{branchId}/dishes`.
  4. Tích hợp gọi REST Client từ `kitchen-service` sang:
     - `catalog-service` để cập nhật CSDL.
     - `order-service` để kiểm tra các đơn nháp bị ảnh hưởng.

### Phase 5: Tích Hợp `order-service` - Cảnh Báo & Chặn Gửi Bếp Món Tạm Hết
* **Mục tiêu:** Bảo vệ tính toàn vẹn của đơn hàng, cảnh báo đơn nháp và ngăn thu ngân gửi món đã hết xuống bếp.
* **Công việc cụ thể:**
  1. Tạo internal API trong `order-service`:
     - `GET /internal/v1/orders/draft-items-check?productId={productId}`: Truy vấn các `order_items` có `status = 'DRAFT'` trong chi nhánh hiện tại.
  2. Cập nhật phương thức `send` (Gửi Bếp) trong `OrderService.java`:
     - Trước khi chuyển `status` của item từ `DRAFT` sang `QUEUED`, gọi `catalog-service` kiểm tra tính khả dụng (`batch-availability-check`).
     - Nếu phát hiện món đã bị khóa trong chi nhánh, ném ngoại lệ `OrderFailure(409, "DISH_TEMPORARILY_OUT_OF_STOCK")`.

### Phase 6: Cơ Chế Tự Động Mở Lại Khi Sang Ngày / Ca Mới
* **Mục tiêu:** Tự động khôi phục trạng thái phục vụ cho các món hết tạm thời theo cấu hình.
* **Công việc cụ thể:**
  1. Tạo `@Scheduled` background job trong `catalog-service` (quét định kỳ mỗi 5 phút hoặc lúc 00:00 hàng ngày theo múi giờ quán):
     - Tìm các bản ghi `product_branch_settings` có `is_available = false` và `available_again_at <= now()`.
     - Cập nhật `is_available = true`, ghi log `RESUME_AUTO_SCHEDULE`.
     - Kích hoạt sự kiện WebSocket thông báo mở lại món.
  2. Tạo hook liên dịch vụ: Khi thu ngân mở ca mới (`shift.opened` từ `cashflow-service` / US-51), cho phép tự động kích hoạt lại các món hết theo ca.

### Phase 7: Kiểm Thử Tự Động (Unit & Integration Tests) & Nghiệm Thu
* **Mục tiêu:** Đảm bảo toàn bộ luồng kiểm thử tự động đạt 100% Pass và không gây hồi quy (regression).
* **Danh sách Test Cases chi tiết:**
  1. `TC-US12-01`: Barista gọi API báo tạm ngưng món $\rightarrow$ Trạng thái `product_branch_settings` chuyển thành `is_available = false`, ghi đúng lý do.
  2. `TC-US12-02`: Đảm bảo tính phân lập chi nhánh $\rightarrow$ Chi nhánh A khóa món, Chi nhánh B cùng tenant vẫn có `is_available = true`.
  3. `TC-US12-03`: Barista mở lại món thủ công $\rightarrow$ Trạng thái chuyển lại `is_available = true`, ghi log `RESUME_MANUAL`.
  4. `TC-US12-04`: WebSocket phát đúng destination `/topic/tenants/{tenantId}/branches/{branchId}/dishes` với đầy đủ payload thông tin món.
  5. `TC-US12-05`: Kiểm tra đơn nháp $\rightarrow$ Khi có 2 đơn nháp chứa món X, API trả về `affectedDraftOrdersCount = 2`.
  6. `TC-US12-06`: Thu ngân gửi bếp (`sendToKitchen`) món đã bị khóa $\rightarrow$ `order-service` từ chối với lỗi `DISH_TEMPORARILY_OUT_OF_STOCK`.
  7. `TC-US12-07`: Job tự động mở lại món $\rightarrow$ Chuyển trạng thái khi `available_again_at` đến hạn.
  8. `TC-US12-08`: Kiểm tra bảo mật và quyền hạn $\rightarrow$ Vai trò `KITCHEN`, `MANAGER`, `OWNER` được phép thao tác; chặn truy cập trái phép.

---

## 6. ĐỊNH NGHĨA HOÀN THÀNH (DEFINITION OF DONE - DOD)
- [ ] File migration Flyway `V4__product_branch_settings.sql` thực thi thành công trên PostgreSQL.
- [ ] API cập nhật trạng thái hoạt động chính xác tại `catalog-service` và `kitchen-service`.
- [ ] WebSocket STOMP broadcast tức thì (< 150ms) tới Web POS khi có thay đổi trạng thái món.
- [ ] `order-service` chặn thành công thao tác gửi bếp các món đang bị tạm ngưng.
- [ ] Bộ kiểm thử Unit Test và Integration Test đạt tỷ lệ Pass 100%.
- [ ] Tài liệu OpenAPI Swagger được cập nhật đầy đủ cho cả `kitchen-service` và `catalog-service`.
- [ ] Toàn bộ mã nguồn tuân thủ kiến trúc phân lập đa tenant và các quyết định kiến trúc QĐ-04, QĐ-05, QĐ-11.
