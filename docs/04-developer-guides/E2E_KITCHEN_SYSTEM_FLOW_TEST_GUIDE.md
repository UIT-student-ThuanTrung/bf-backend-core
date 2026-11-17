# 🍳 Sổ Tay Kiểm Thử Tích Hợp Toàn Diện (E2E Integration Test Guide) - Kitchen Service Focus

Tài liệu này cung cấp kịch bản kiểm thử tích hợp đầu-cuối (**End-to-End E2E**) cho luồng hoạt động trung tâm của nhà hàng: **từ cấu hình trạm bếp/quầy bar, sơ đồ bàn, mở bàn, điều phối món đa trạm tự động, đến tạm tính, thanh toán và kiểm soát bảo mật vành đai**.

> [!NOTE]
> **Phạm vi kiểm thử (Scope):**
> Kịch bản này kiểm thử tích hợp xuyên suốt các microservice đã ổn định trong hệ thống: `kitchen-service` (:8086), `table-service` (:8085), `catalog-service` (:8081), `order-service` (:8082), và `auth-service` (:8083) / API Gateway (:8080).
> **Loại trừ rõ ràng:** Hai nhánh tính năng đang phát triển / chưa hoàn thành review là **US-11** (Cập nhật trạng thái chế biến KDS realtime qua STOMP WebSocket) và **US-12** (Cảnh báo KDS báo hết món tức thời).

---

## 🏗️ 1. Kiến Trúc Luồng Nghiệp Vụ Tích Hợp

Sơ đồ tuần tự thể hiện sự phối hợp giữa Thu ngân (POS), Khách hàng, Quản trị viên, và các Microservices nội bộ:

```mermaid
sequenceDiagram
    autonumber
    actor Admin as Quản lý / Chủ quán (OWNER)
    actor Cashier as Thu ngân (CASHIER)
    actor Cook as Đầu bếp (KITCHEN)
    participant GW as API Gateway :8080
    participant TableSvc as table-service :8085
    participant OrderSvc as order-service :8082
    participant KitchenSvc as kitchen-service :8086
    participant DB as PostgreSQL DBs

    Note over Admin, KitchenSvc: Phase 1: Thiết lập Trạm Bếp & Quy tắc Định tuyến (US-39)
    Admin ->> KitchenSvc: POST /api/v1/kitchen/prep-areas (Bếp Nóng - Default, LAN Printer)
    Admin ->> KitchenSvc: POST /api/v1/kitchen/prep-areas (Quầy Bar)
    Admin ->> KitchenSvc: POST /mappings (Category Đồ Uống -> Quầy Bar, Priority 5)
    Admin ->> KitchenSvc: POST /mappings (Product Trà Sữa Nồi Đất -> Bếp Nóng, Priority 10)
    Admin ->> KitchenSvc: POST /staff-assignments (Gán Cook vào Bếp Nóng theo QĐ-11)
    Cook ->> KitchenSvc: GET /my-stations (Chỉ thấy Bếp Nóng)
    Admin ->> KitchenSvc: GET /my-stations (Thấy tất cả Bếp Nóng + Quầy Bar)

    Note over Cashier, TableSvc: Phase 2: Sơ đồ bàn & Đón khách (US-07 & US-26)
    Admin ->> TableSvc: Tạo Khu Vực Sân Vườn & Bàn B01 (Ban đầu AVAILABLE)
    Cashier ->> TableSvc: POST /lock (Khóa bàn khi xếp chỗ - Pessimistic Lock)
    OrderSvc ->> TableSvc: PUT /internal/v1/tables/{id}/status (OCCUPIED)

    Note over OrderSvc, KitchenSvc: Phase 3: Điều phối món Order sang Bếp / Bar
    OrderSvc ->> KitchenSvc: POST /internal/v1/kitchen/route-items (Order 3 món kèm X-Internal-Secret)
    Note over KitchenSvc: 1. Trà sữa nồi đất -> Bếp Nóng (Product Override P10)<br/>2. Trà đào cam sả -> Quầy Bar (Category Mapping P5)<br/>3. Món mới chưa gán -> Bếp Nóng (Default Fallback P0)
    KitchenSvc -->> OrderSvc: 200 OK (Kèm routing info & cấu hình máy in LAN IP/Port)

    Note over Cashier, TableSvc: Phase 4: Tạm tính, Thanh toán & Trả bàn
    Cashier ->> TableSvc: PUT /internal/v1/tables/{id}/status (BILLING - In tạm tính)
    Cashier ->> TableSvc: PUT /internal/v1/tables/{id}/status (AVAILABLE - Đã thanh toán)
    Cashier ->> TableSvc: DELETE /lock (Giải phóng khóa bàn)

    Note over Admin, KitchenSvc: Phase 5: Kiểm tra Bảo mật & Ngăn chặn IDOR
    Admin ->> KitchenSvc: Sai X-Internal-Secret -> 401 Unauthorized
    Admin ->> KitchenSvc: Thử xóa Trạm Mặc Định -> 400 Bad Request
    Cook ->> KitchenSvc: Thử truy cập Branch khác -> 403 Forbidden
```

---

## 🔌 2. Danh Sách Cổng & Header Xác Thực

| Service | Port | Trách Nhiệm Chính trong Luồng E2E |
| :--- | :--- | :--- |
| **Central Gateway** | `8080` | Điểm vào tập trung, điều phối routing & kiểm tra JWT |
| **Catalog Service** | `8081` | Quản lý Thực đơn, Danh mục đồ ăn/uống, Sản phẩm |
| **Order Service** | `8082` | Đặt món, gọi internal sang Kitchen Service & Table Service |
| **Auth Service** | `8083` | Cấp token, xác thực danh tính, phân quyền vai trò |
| **Table Service** | `8085` | Quản lý Sơ đồ bàn, Vòng đời trạng thái bàn, Cơ chế Khóa bàn |
| **Kitchen Service** | `8086` | Thiết lập Trạm bếp, Mapping phân món, Phân quyền KDS (QĐ-11), Định tuyến LAN |

### Các Header bắt buộc khi gọi API:
- **API nghiệp vụ người dùng (`/api/v1/...`):**
  - `Authorization`: `Bearer <jwt_token>` (Hoặc mock context tùy theo cấu hình dev)
  - `X-Tenant-Id`: `11111111-1111-1111-1111-111111111111`
  - `X-Branch-Id`: `22222222-2222-2222-2222-222222222222`
  - `X-User-Id`: UUID của người gọi
  - `X-User-Role`: `OWNER`, `CASHIER`, hoặc `KITCHEN`
- **API nội bộ liên service (`/internal/v1/...`):**
  - `X-Internal-Secret`: `bf-internal-secret-token-2026`
  - `X-Tenant-Id`: `11111111-1111-1111-1111-111111111111`
  - `X-Branch-Id`: `22222222-2222-2222-2222-222222222222`

---

## 📑 3. Kịch Bản Kiểm Thử Chi Tiết 5 Giai Đoạn (18 Bước)

### 🟢 Phase 1: Thiết lập Trạm Bếp, Quầy Bar & Gán Món (US-39)

Mục tiêu: Thiết lập cấu trúc nhà bếp đa trạm, cấu hình máy in hóa đơn nhiệt qua mạng LAN (IP, Port), gán danh mục và gán đè sản phẩm đặc thù theo nguyên tắc ưu tiên, sau đó phân quyền trạm theo quy định **QĐ-11**.

#### 1.1 Tạo Trạm Bếp Nóng (Tự động thành Default Station)
- **Method / URL:** `POST http://localhost:8086/api/v1/kitchen/prep-areas`
- **Headers:** `X-Tenant-Id`, `X-Branch-Id`, `X-User-Role: OWNER`
- **Request Body:**
  ```json
  {
    "areaCode": "BEP_NONG",
    "areaName": "Bếp Nóng Tầng 1",
    "printerName": "Epson Bếp T88",
    "printerIp": "192.168.1.200",
    "printerPort": 9100,
    "sortOrder": 1
  }
  ```
- **Kỳ vọng:** `201 Created` (hoặc `200/409` nếu đã tồn tại). Trạm đầu tiên tạo sẽ tự động được gán `isDefault = true`. Lưu lại `prepAreaId`.

#### 1.2 Tạo Trạm Quầy Bar
- **Method / URL:** `POST http://localhost:8086/api/v1/kitchen/prep-areas`
- **Request Body:**
  ```json
  {
    "areaCode": "QUAY_BAR",
    "areaName": "Quầy Pha Chế Bar",
    "printerName": "Xprinter Bar LAN",
    "printerIp": "192.168.1.150",
    "printerPort": 9100,
    "isDefault": false,
    "sortOrder": 2
  }
  ```
- **Kỳ vọng:** `201 Created`. Lưu lại `barAreaId`.

#### 1.3 Xem Danh Sách Trạm Chế Biến của Chi Nhánh
- **Method / URL:** `GET http://localhost:8086/api/v1/kitchen/prep-areas?branchId={{branchId}}`
- **Kỳ vọng:** `200 OK`. Danh sách trả về có cả 2 trạm `BEP_NONG` và `QUAY_BAR`.

#### 1.4 Gán Toàn Bộ Danh Mục "Đồ Uống" -> Quầy Bar (Priority 5)
- **Method / URL:** `POST http://localhost:8086/api/v1/kitchen/prep-areas/{{barAreaId}}/mappings?branchId={{branchId}}`
- **Request Body:**
  ```json
  {
    "targetType": "CATEGORY",
    "targetIds": ["{{drinkCategoryId}}"],
    "priority": 5
  }
  ```
- **Kỳ vọng:** `200 OK`. Quy tắc định tuyến cấp danh mục được lưu trữ.

#### 1.5 Gán Ghi Đè Riêng Món "Trà Sữa Nồi Đất" -> Bếp Nóng (Priority 10 Override)
- **Nghiệp vụ:** Mặc dù "Trà Sữa Nồi Đất" thuộc danh mục "Đồ Uống", nhưng vì món này cần đun nóng bằng bếp than/nồi đất nên phải chuyển vào Bếp Nóng thay vì Quầy Bar.
- **Method / URL:** `POST http://localhost:8086/api/v1/kitchen/prep-areas/{{prepAreaId}}/mappings?branchId={{branchId}}`
- **Request Body:**
  ```json
  {
    "targetType": "PRODUCT",
    "targetIds": ["{{claypotMilkTeaProductId}}"],
    "priority": 10
  }
  ```
- **Kỳ vọng:** `200 OK`. Quy tắc cấp Product có độ ưu tiên cao hơn (10 > 5) sẽ ghi đè Category.

#### 1.6 Phân Quyền Nhân Viên KDS Vào Bếp Nóng (QĐ-11)
- **Method / URL:** `POST http://localhost:8086/api/v1/kitchen/staff-assignments?branchId={{branchId}}`
- **Request Body:**
  ```json
  {
    "userId": "{{kitchenUserId}}",
    "prepAreaIds": ["{{prepAreaId}}"]
  }
  ```
- **Kỳ vọng:** `200 OK`.

#### 1.7 Nhân Viên KITCHEN Kiểm Tra Trạm Được Phép Thao Tác
- **Method / URL:** `GET http://localhost:8086/api/v1/kitchen/prep-areas/my-stations?branchId={{branchId}}`
- **Headers:** `X-User-Id: {{kitchenUserId}}`, `X-User-Role: KITCHEN`
- **Kỳ vọng:** `200 OK`. Kết quả chỉ hiển thị duy nhất trạm `BEP_NONG`.

#### 1.8 Quản Trị Viên OWNER Kiểm Tra Trạm Được Phép Thao Tác
- **Method / URL:** `GET http://localhost:8086/api/v1/kitchen/prep-areas/my-stations?branchId={{branchId}}`
- **Headers:** `X-User-Id: {{ownerUserId}}`, `X-User-Role: OWNER`
- **Kỳ vọng:** `200 OK`. Theo QĐ-11, OWNER có toàn quyền xem tất cả trạm của chi nhánh (hiển thị cả Bếp Nóng và Quầy Bar).

---

### 🟡 Phase 2: Thiết lập Sơ đồ Bàn & Vòng Đời Bàn Ăn (US-07 & US-26)

Mục tiêu: Tạo khu vực ăn uống, tạo bàn, lấy tổng quan sơ đồ bàn, thực hiện khóa bàn (pessimistic lock) khi xếp chỗ cho khách và kích hoạt trạng thái mở bàn `OCCUPIED`.

#### 2.1 Tạo Khu Vực Phòng Ăn (Dining Area)
- **Method / URL:** `POST http://localhost:8085/api/v1/areas`
- **Request Body:**
  ```json
  {
    "areaCode": "KV_SAN_VUON",
    "areaName": "Khu Vực Sân Vườn",
    "sortOrder": 1
  }
  ```
- **Kỳ vọng:** `201 Created`. Lưu lại `areaId`.

#### 2.2 Tạo Bàn Ăn (Ban Đầu AVAILABLE)
- **Method / URL:** `POST http://localhost:8085/api/v1/tables`
- **Request Body:**
  ```json
  {
    "areaId": "{{areaId}}",
    "tableCode": "B01",
    "tableName": "Bàn Sân Vườn 01",
    "capacity": 4,
    "sortOrder": 1
  }
  ```
- **Kỳ vọng:** `201 Created`. Bàn được khởi tạo với trạng thái `status: "AVAILABLE"` và `isLocked: false`. Lưu lại `tableId`.

#### 2.3 Xem Sơ Đồ Bàn Toàn Chi Nhánh (Overview Snapshot)
- **Method / URL:** `GET http://localhost:8085/api/v1/tables/overview?branchId={{branchId}}`
- **Kỳ vọng:** `200 OK`. Trả về cây danh sách khu vực cùng trạng thái tức thời của từng bàn.

#### 2.4 Khách Vào Bàn -> Thu Ngân Khóa Bàn (Pessimistic Lock)
- **Method / URL:** `POST http://localhost:8085/api/v1/tables/{{tableId}}/lock?branchId={{branchId}}`
- **Request Body:**
  ```json
  {
    "lockedBy": "Thu Ngân Ca Sáng"
  }
  ```
- **Kỳ vọng:** `200 OK`. Bàn chuyển sang `isLocked: true`, ngăn chặn đồng thời 2 thu ngân hoặc khách quét QR mở trùng bàn.

#### 2.5 [REST Internal] Chuyển Trạng Thái Bàn sang OCCUPIED
- **Method / URL:** `PUT http://localhost:8085/internal/v1/tables/{{tableId}}/status?branchId={{branchId}}`
- **Headers:** `X-Internal-Secret: bf-internal-secret-token-2026`
- **Request Body:**
  ```json
  {
    "status": "OCCUPIED"
  }
  ```
- **Kỳ vọng:** `200 OK`. Bàn chính thức có khách ngồi và đang phục vụ.

---

### 🔵 Phase 3: Điều Phối Thực Đơn & Định Tuyến Order Sang Bếp/Bar

Mục tiêu: Order Service điều phối một đơn hàng gồm 3 món có đặc thù khác nhau sang `kitchen-service` qua REST API nội bộ `/internal/v1/kitchen/route-items`. Hệ thống tự động phân loại đúng trạm và đính kèm thông tin in nhiệt LAN ESC/POS.

#### 3.1 [REST Internal] Điều Phối Đơn Hàng 3 Món
- **Method / URL:** `POST http://localhost:8086/internal/v1/kitchen/route-items`
- **Headers:**
  - `X-Internal-Secret: bf-internal-secret-token-2026`
  - `X-Tenant-Id: {{tenantId}}`
  - `X-Branch-Id: {{branchId}}`
- **Request Body:**
  ```json
  {
    "items": [
      {
        "orderItemId": "11111111-0000-0000-0000-000000000001",
        "productId": "{{claypotMilkTeaProductId}}",
        "categoryId": "{{drinkCategoryId}}",
        "productName": "Trà Sữa Nồi Đất (Product Override)",
        "quantity": 2,
        "note": "Ít ngọt"
      },
      {
        "orderItemId": "11111111-0000-0000-0000-000000000002",
        "productId": "{{peachTeaProductId}}",
        "categoryId": "{{drinkCategoryId}}",
        "productName": "Trà Đào Cam Sả (Category Mapping)",
        "quantity": 1,
        "note": "Không đá"
      },
      {
        "orderItemId": "11111111-0000-0000-0000-000000000003",
        "productId": "{{unmappedDishProductId}}",
        "categoryId": "eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee",
        "productName": "Món Lạ Chưa Gán (Default Fallback)",
        "quantity": 1
      }
    ]
  }
  ```
- **Kỳ vọng phản hồi (`200 OK`):**
  1. `Trà Sữa Nồi Đất` -> Được định tuyến về **Bếp Nóng** (`prepAreaCode: "BEP_NONG"`), máy in `192.168.1.200:9100` (nhờ quy tắc Product Override Priority 10).
  2. `Trà Đào Cam Sả` -> Được định tuyến về **Quầy Bar** (`prepAreaCode: "QUAY_BAR"`), máy in `192.168.1.150:9100` (nhờ Category Mapping Priority 5).
  3. `Món Lạ Chưa Gán` -> Được định tuyến về **Bếp Nóng** (`prepAreaCode: "BEP_NONG"`), máy in `192.168.1.200:9100` (nhờ cơ chế fallback về Trạm Mặc định - Default Station).

---

### 🟣 Phase 4: In Tạm Tính, Thanh Toán & Trả Bàn (Table Lifecycle Completion)

Mục tiêu: Hoàn tất vòng đời phục vụ của bàn ăn: từ `OCCUPIED` sang `BILLING`, sang `AVAILABLE`, và giải phóng khóa bàn.

#### 4.1 In Hóa Đơn Tạm Tính -> Bàn Chuyển Sang BILLING
- **Method / URL:** `PUT http://localhost:8085/internal/v1/tables/{{tableId}}/status?branchId={{branchId}}`
- **Request Body:** `{ "status": "BILLING" }`
- **Kỳ vọng:** `200 OK`. Bàn cập nhật trạng thái `BILLING` (khách đang kiểm tra hóa đơn).

#### 4.2 Khách Thanh Toán Xong -> Bàn Chuyển Về AVAILABLE
- **Method / URL:** `PUT http://localhost:8085/internal/v1/tables/{{tableId}}/status?branchId={{branchId}}`
- **Request Body:** `{ "status": "AVAILABLE" }`
- **Kỳ vọng:** `200 OK`. Bàn sẵn sàng cho lượt khách tiếp theo.

#### 4.3 Giải Phóng Khóa Bàn (Unlock Bàn)
- **Method / URL:** `DELETE http://localhost:8085/api/v1/tables/{{tableId}}/lock?branchId={{branchId}}`
- **Request Body:** `{ "lockedBy": "Thu Ngân Ca Sáng" }`
- **Kỳ vọng:** `200 OK`.

#### 4.4 Kiểm Tra Chi Tiết Bàn Ăn Sau Hoàn Tất
- **Method / URL:** `GET http://localhost:8085/api/v1/tables/{{tableId}}?branchId={{branchId}}`
- **Kỳ vọng:** `200 OK`, `status: "AVAILABLE"`, `isLocked: false`.

---

### 🔴 Phase 5: Kiểm Tra Bảo Mật Vành Đai & Ngăn Chặn IDOR Đa Chi Nhánh

Mục tiêu: Đảm bảo các hàng rào phòng thủ bảo mật của hệ thống hoạt động tuyệt đối an toàn.

#### 5.1 Gọi API Nội Bộ Với Secret Sai
- **Method / URL:** `POST http://localhost:8086/internal/v1/kitchen/route-items`
- **Headers:** `X-Internal-Secret: wrong-invalid-secret-key`
- **Kỳ vọng:** `401 Unauthorized`. Ngăn chặn triệt để truy cập trái phép vào mạng dịch vụ lõi.

#### 5.2 Xóa Trạm Mặc Định (Default Station)
- **Method / URL:** `DELETE http://localhost:8086/api/v1/kitchen/prep-areas/{{prepAreaId}}?branchId={{branchId}}`
- **Kỳ vọng:** `400 Bad Request`. Bếp mặc định là nơi tiếp nhận các món chưa phân loại, không được phép xóa khi chưa chỉ định trạm mặc định mới.

#### 5.3 Nhân Viên KITCHEN Truy Cập Chéo Chi Nhánh Khác (Cross-Branch IDOR)
- **Method / URL:** `GET http://localhost:8086/api/v1/kitchen/prep-areas?branchId={{otherBranchId}}`
- **Headers:** `X-User-Role: KITCHEN`
- **Kỳ vọng:** `403 Forbidden`. Nhân viên bếp bị giới hạn nghiêm ngặt trong phạm vi chi nhánh được giao việc.

#### 5.4 Quản Trị Viên OWNER Truy Cập Chi Nhánh Khác Cùng Khách Thuê
- **Method / URL:** `GET http://localhost:8086/api/v1/kitchen/prep-areas?branchId={{otherBranchId}}`
- **Headers:** `X-User-Role: OWNER`
- **Kỳ vọng:** `200 OK`. Chủ chuỗi nhà hàng có quyền kiểm tra cấu hình trên tất cả các chi nhánh của mình.

---

## 🚀 4. Hướng Dẫn Chạy Test Tự Động Bằng Postman

1. **Khởi động các dịch vụ liên quan:**
   ```bash
   # Terminal 1: Khởi động Database & hạ tầng
   docker compose -f infra/docker-compose.yml up -d

   # Terminal 2: Table Service (:8085)
   .\gradlew.bat :table-service:bootRun

   # Terminal 3: Kitchen Service (:8086)
   .\gradlew.bat :kitchen-service:bootRun
   ```

2. **Import vào Postman:**
   - Mở Postman -> Chọn **Import**.
   - Chọn 2 file nằm trong thư mục `docs/postman/`:
     * File Collection: [E2E_Kitchen_System_Flow_Postman_Collection.json](file:///d:/bf-backend-core/docs/postman/E2E_Kitchen_System_Flow_Postman_Collection.json)
     * File Environment: [BF_Backend_Local.postman_environment.json](file:///d:/bf-backend-core/docs/postman/BF_Backend_Local.postman_environment.json)

3. **Chạy Toàn Bộ Test Suite Trong 1 Click (Postman Collection Runner):**
   - Chọn Collection **"BF E2E Kitchen & System Integration Test Flow"**.
   - Chọn Environment **"BF_Backend_Local"**.
   - Bấm **Run Collection** -> Chọn tất cả 18 requests -> Bấm **Run**.
   - Toàn bộ các biến `prepAreaId`, `barAreaId`, `areaId`, `tableId` được tự động trích xuất và truyền xuyên suốt giữa các request mà không cần thao tác tay.

---

## 🔍 5. Tiêu Chuẩn Nghiệm Thu (Acceptance Criteria)

- [x] Đầy đủ 5 Phase kiểm thử bao phủ toàn bộ vòng đời đơn hàng, bàn ăn và trạm chế biến.
- [x] Thuật toán điều phối món xác nhận chính xác thứ tự ưu tiên: `Product Override (10)` > `Category Mapping (5)` > `Default Station Fallback (0)`.
- [x] Cơ chế phân quyền trạm KDS tuân thủ nghiêm ngặt **QĐ-11** (Nhân viên chỉ thấy trạm được phân công, Chủ quán thấy toàn bộ).
- [x] Cơ chế Khóa bàn (Pessimistic Lock) và vòng đời `AVAILABLE -> OCCUPIED -> BILLING -> AVAILABLE` vận hành trơn tru.
- [x] Các rào chắn bảo mật `X-Internal-Secret` và kiểm soát truy cập chéo chi nhánh (IDOR Prevention) đều trả về mã lỗi chuẩn (`401`, `403`, `400`).
