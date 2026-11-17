# 🌐 Sổ Tay Kiểm Thử Tích Hợp Toàn Diện (Full-Cycle E2E System Test Guide)

Tài liệu này cung cấp kịch bản kiểm thử tích hợp đầu-cuối (**Full-Cycle End-to-End**) khép kín toàn bộ chuỗi cung ứng và vận hành của nhà hàng F&B SaaS:
**Từ Nhập kho & Tồn đầu kỳ $\rightarrow$ Tạo thực đơn $\rightarrow$ Lập công thức định lượng (BOM) & Quy đổi đơn vị $\rightarrow$ Thiết lập trạm Bếp & Quầy Bar $\rightarrow$ Mở bàn & Khóa bàn $\rightarrow$ Đặt món & Điều phối trạm chế biến $\rightarrow$ Dự toán tiêu hao kho $\rightarrow$ In tạm tính & Thanh toán $\rightarrow$ Kiểm soát bảo mật vành đai & IDOR đa chi nhánh.**

> [!NOTE]
> **Phạm vi kiểm thử (Scope):**
> Kịch bản này kiểm thử tích hợp xuyên suốt tất cả các microservice đã hoàn thiện và được kiểm duyệt trong hệ thống:
> - `inventory-service` (:8087 / :8086)
> - `catalog-service` (:8081)
> - `recipe-service` (:8084)
> - `kitchen-service` (:8086)
> - `table-service` (:8085)
> - `order-service` (:8082)
> - `auth-service` (:8083) / API Gateway (:8080)
>
> **Loại trừ rõ ràng:** Hai nhánh tính năng đang phát triển / chưa hoàn thành review: **US-11** (Cập nhật trạng thái chế biến KDS realtime qua WebSocket) và **US-12** (Cảnh báo KDS báo hết món tức thời).

---

## 🏗️ 1. Sơ Đồ Kiến Trúc Luồng Nghiệp Vụ Khép Kín (9 Phases)

```mermaid
sequenceDiagram
    autonumber
    actor Storekeeper as Quản lý Kho (STOREKEEPER)
    actor Owner as Chủ quán / Quản lý (OWNER)
    actor Cashier as Thu ngân (CASHIER)
    actor Cook as Đầu bếp (KITCHEN)
    participant Inventory as inventory-service :8087
    participant Catalog as catalog-service :8081
    participant Recipe as recipe-service :8084
    participant Kitchen as kitchen-service :8086
    participant Table as table-service :8085
    participant Order as order-service :8082

    Note over Storekeeper, Inventory: Phase 1: Quản trị Kho Vận & Nhập Tồn Đầu Kỳ
    Storekeeper ->> Inventory: POST /api/v1/ingredients (Cốt Trà Ô Long, Sữa Tươi, Đào Ngâm)
    Storekeeper ->> Inventory: POST /opening-stock (Nhập số dư kho ban đầu)
    Storekeeper ->> Inventory: GET /stock-balances (Xác nhận tồn kho ban đầu)

    Note over Owner, Catalog: Phase 2: Thực Đơn & Danh Mục Món
    Owner ->> Catalog: POST /api/v1/categories (Trà Sữa & Trà Trái Cây)
    Owner ->> Catalog: POST /api/v1/products (Trà Sữa Nồi Đất, Trà Đào Cam Sả, Bắp Nướng)

    Note over Owner, Recipe: Phase 3: Định Lượng Công Thức BOM (Two-Phase Execution)
    Owner ->> Recipe: POST /products/{id} (Trà Sữa Nồi Đất: 30g Trà + 150ml Sữa)
    Note over Recipe: Two-Phase: Gọi Catalog xác thực món, gọi Inventory xác thực UoM
    Owner ->> Recipe: GET /deductions?quantity=2 (Dự toán: 60g -> 0.06kg Trà, 300ml -> 0.3L Sữa)

    Note over Owner, Kitchen: Phase 4: Thiết Lập Trạm Bếp, Quầy Bar & Phân Quyền KDS
    Owner ->> Kitchen: POST /prep-areas (Bếp Nóng - Default Station, LAN Printer 192.168.1.200)
    Owner ->> Kitchen: POST /prep-areas (Quầy Bar - LAN Printer 192.168.1.150)
    Owner ->> Kitchen: POST /mappings (Category Đồ Uống -> Bar; Override Trà Sữa Nồi Đất -> Bếp Nóng)
    Owner ->> Kitchen: POST /staff-assignments (Gán Cook vào Bếp Nóng theo QĐ-11)
    Cook ->> Kitchen: GET /my-stations (Chỉ thấy Bếp Nóng)

    Note over Cashier, Table: Phase 5: Sơ Đồ Bàn & Khóa Bàn Xếp Chỗ
    Cashier ->> Table: POST /lock (Khóa bàn B01 - Pessimistic Lock)
    Order ->> Table: PUT /internal/v1/tables/{id}/status (OCCUPIED)

    Note over Order, Kitchen: Phase 6: Điều Phối Thực Đơn & Định Tuyến Bếp Tự Động
    Order ->> Kitchen: POST /internal/v1/kitchen/route-items (Đơn 3 món)
    Note over Kitchen: 1. Trà Sữa Nồi Đất -> Bếp Nóng (Product Override P10)<br/>2. Trà Đào Cam Sả -> Quầy Bar (Category P5)<br/>3. Bắp Nướng Bơ -> Bếp Nóng (Default Fallback P0)

    Note over Cashier, Inventory: Phase 7: Tiêu Hao Kho Sau Bán Hàng
    Order ->> Recipe: GET /deductions (Tính toán tổng lượng trừ kho cho đơn hàng)
    Storekeeper ->> Inventory: GET /stock-balances (Kiểm tra đối soát số dư kho sau khi bán)

    Note over Cashier, Table: Phase 8: Tạm Tính, Thanh Toán & Trả Bàn
    Cashier ->> Table: PUT /status (BILLING - In hóa đơn tạm tính)
    Cashier ->> Table: PUT /status (AVAILABLE - Đã thanh toán xong)
    Cashier ->> Table: DELETE /lock (Giải phóng khóa bàn)
    Cashier ->> Table: GET /tables/{id} (Xác nhận bàn sạch sẽ, sẵn sàng đón khách mới)

    Note over Owner, Kitchen: Phase 9: Kiểm Tra Bảo Mật Vành Đai & IDOR
    Owner ->> Kitchen: Sai X-Internal-Secret -> 401 Unauthorized
    Owner ->> Kitchen: Xóa Trạm Mặc Định -> 400 Bad Request
    Cook ->> Kitchen: Truy cập chéo chi nhánh -> 403 Forbidden
```

---

## 🔌 2. Danh Sách Cổng & Header Xác Thực Toàn Hệ Thống

| Microservice | Cổng Local | Vai Trò trong Luồng E2E Toàn Diện |
| :--- | :---: | :--- |
| **`Central Gateway`** | `8080` | Điểm vào tập trung, điều phối JWT và OpenAPI Docs |
| **`catalog-service`** | `8081` | Quản lý danh mục, món ăn, giá bán và cấu hình chi nhánh |
| **`order-service`** | `8082` | Quản lý đơn hàng, điều phối sang Table, Kitchen, Recipe |
| **`auth-service`** | `8083` | Xác thực đăng nhập, cấp JWT RS256, kiểm tra quyền theo Role |
| **`recipe-service`** | `8084` | Quản lý công thức định lượng (BOM), quy đổi đơn vị đo lường |
| **`table-service`** | `8085` | Quản lý khu vực bàn ăn, khóa bàn, vòng đời trạng thái bàn |
| **`kitchen-service`** | `8086` | Thiết lập trạm bếp, máy in nhiệt LAN, phân món thông minh |
| **`inventory-service`**| `8087`* | Quản lý nguyên vật liệu thô, nhập kho đầu kỳ, số dư tồn kho |

*\* Ghi chú: Chạy `inventory-service` trên cổng `8087` bằng lệnh `PORT=8087 .\gradlew.bat :inventory-service:bootRun` để tránh trùng cổng `8086` với `kitchen-service`.*

### Cấu trúc Header chuẩn tắc:
- **API nghiệp vụ người dùng (`/api/v1/...`):**
  - `X-Tenant-Id`: `11111111-1111-1111-1111-111111111111`
  - `X-Branch-Id`: `22222222-2222-2222-2222-222222222222`
  - `X-User-Id`: UUID của người gọi (`ownerUserId`, `kitchenUserId`, `storekeeperUserId`)
  - `X-User-Role`: `OWNER`, `KITCHEN`, `CASHIER`, `STOREKEEPER`
- **API liên dịch vụ nội bộ (`/internal/v1/...`):**
  - `X-Internal-Secret`: `bf-internal-secret-token-2026`
  - `X-Tenant-Id`: UUID gian hàng
  - `X-Branch-Id`: UUID chi nhánh

---

## 📑 3. Kịch Bản Kiểm Thử Chi Tiết 9 Giai Đoạn (39 Bước)

### 🟢 Phase 1: Quản Trị Kho Vận & Nhập Tồn Đầu Kỳ (`inventory-service`)

1. **1.1 Khởi tạo Nguyên liệu thô "Cốt Trà Ô Long"**
   - **Method / URL:** `POST {{inventoryBaseUrl}}/api/v1/ingredients`
   - **Request Body:**
     ```json
     {
       "ingredientCode": "TRA_OLONG_BOM",
       "name": "Cốt Trà Ô Long Đặc Biệt",
       "baseUnit": "kg",
       "groupName": "Trà & Cốt Pha Chế",
       "minStock": 5.0,
       "units": [{ "unitName": "g", "factorToBase": 0.001 }],
       "allowDuplicateName": true,
       "kind": "RAW"
     }
     ```
   - **Kỳ vọng:** `200/201 Created`. Tự động lưu `rawTeaId`.
2. **1.2 Khởi tạo Nguyên liệu thô "Sữa Tươi Thanh Trùng"**
   - **Method / URL:** `POST {{inventoryBaseUrl}}/api/v1/ingredients`
   - **Payload:** `baseUnit: "lít"`, `unitName: "ml"`, `factorToBase: 0.001`. Tự động lưu `rawMilkId`.
3. **1.3 Khởi tạo Nguyên liệu thô "Đào Ngâm Giòn Hộp"**
   - **Method / URL:** `POST {{inventoryBaseUrl}}/api/v1/ingredients`
   - **Payload:** `baseUnit: "hộp"`, `unitName: "miếng"`, `factorToBase: 0.125`. Tự động lưu `rawPeachId`.
4. **1.4 - 1.6 Nhập tồn kho đầu kỳ (Opening Stock)**
   - `POST {{inventoryBaseUrl}}/api/v1/ingredients/{{rawTeaId}}/opening-stock`: Nhập 20 kg Cốt Trà giá 150.000đ/kg.
   - `POST {{inventoryBaseUrl}}/api/v1/ingredients/{{rawMilkId}}/opening-stock`: Nhập 50 lít Sữa Tươi giá 35.000đ/lít.
   - `POST {{inventoryBaseUrl}}/api/v1/ingredients/{{rawPeachId}}/opening-stock`: Nhập 30 hộp Đào Ngâm giá 40.000đ/hộp.
   - **Kỳ vọng:** `200 OK` (hoặc `409` nếu đã nhập trước đó).
5. **1.7 Truy vấn số dư tồn kho chi nhánh (Stock Balances Snapshot)**
   - `GET {{inventoryBaseUrl}}/api/v1/stock-balances`
   - **Kỳ vọng:** `200 OK`, danh sách trả về đầy đủ các nguyên liệu cùng số lượng tồn và giá trị kho.

---

### 🟡 Phase 2: Thực Đơn & Danh Mục Món (`catalog-service`)

1. **2.1 Tạo Danh mục Đồ Uống: "Trà Sữa & Trà Trái Cây"**
   - `POST {{catalogBaseUrl}}/api/v1/categories` -> Lưu `drinkCategoryId`.
2. **2.2 Tạo Món: "Trà Sữa Nồi Đất"**
   - `POST {{catalogBaseUrl}}/api/v1/products` -> Lưu `claypotMilkTeaProductId` (Món cần đun nóng).
3. **2.3 Tạo Món: "Trà Đào Cam Sả"**
   - `POST {{catalogBaseUrl}}/api/v1/products` -> Lưu `peachTeaProductId` (Món pha chế lạnh).
4. **2.4 Tạo Món Ăn Kèm: "Bắp Nướng Bơ"**
   - `POST {{catalogBaseUrl}}/api/v1/products` -> Lưu `unmappedDishProductId` (Món ăn kèm chưa gán trạm).

---

### 🟠 Phase 3: Định Lượng Công Thức BOM & Quy Đổi Đơn Vị (`recipe-service`)

1. **3.1 Thiết lập công thức BOM cho "Trà Sữa Nồi Đất"**
   - **Method / URL:** `POST {{recipeBaseUrl}}/api/v1/recipes/products/{{claypotMilkTeaProductId}}`
   - **Request Body:**
     ```json
     {
       "items": [
         { "rawMaterialId": "{{rawTeaId}}", "quantity": 30.0, "unit": "g" },
         { "rawMaterialId": "{{rawMilkId}}", "quantity": 150.0, "unit": "ml" }
       ]
     }
     ```
   - **Cơ chế:** Two-Phase Atomic Execution tự động gọi `catalog-service` xác thực món ăn và gọi `inventory-service` xác thực nguyên liệu và đơn vị tính tương thích.
   - **Kỳ vọng:** `200 OK`.
2. **3.2 Thiết lập công thức BOM cho "Trà Đào Cam Sả"**
   - `POST {{recipeBaseUrl}}/api/v1/recipes/products/{{peachTeaProductId}}`
   - Định lượng: `25g` Trà Ô Long + `2 miếng` Đào Ngâm (`customFactor: 0.125`).
3. **3.3 Dự toán trừ tồn kho khi bán 2 ly Trà Sữa Nồi Đất**
   - `GET {{recipeBaseUrl}}/api/v1/recipes/products/{{claypotMilkTeaProductId}}/deductions?quantity=2`
   - **Kỳ vọng:** `200 OK`. `UnitConversionEngine` tự động quy đổi:
     * $30g \times 2 = 60g = 0.06\text{ kg}$ Cốt Trà.
     * $150ml \times 2 = 300ml = 0.3\text{ lít}$ Sữa Tươi.

---

### 🔵 Phase 4: Thiết Lập Trạm Bếp, Quầy Bar & Phân Quyền KDS (US-39 `kitchen-service`)

1. **4.1 - 4.3 Cấu hình trạm chế biến & Máy in nhiệt LAN ESC/POS**
   - Tạo Trạm Bếp Nóng (`BEP_NONG`, máy in LAN `192.168.1.200:9100`) -> Tự động thành Default Station.
   - Tạo Trạm Quầy Bar (`QUAY_BAR`, máy in LAN `192.168.1.150:9100`).
   - Lấy danh sách trạm chế biến của chi nhánh.
2. **4.4 - 4.5 Cấu hình phân luồng thông minh (Rule Mapping)**
   - Gán toàn bộ danh mục "Trà Sữa & Trà Trái Cây" -> Quầy Bar (Priority 5).
   - Gán đè riêng món "Trà Sữa Nồi Đất" -> Bếp Nóng (Priority 10 Override).
3. **4.6 - 4.8 Phân quyền KDS theo QĐ-11**
   - Phân quyền nhân viên `KITCHEN` vào Trạm Bếp Nóng.
   - Nhân viên `KITCHEN` gọi `/my-stations` $\rightarrow$ Chỉ thấy đúng Bếp Nóng.
   - Quản lý `OWNER` gọi `/my-stations` $\rightarrow$ Thấy tất cả các trạm trong chi nhánh.

---

### 🟣 Phase 5: Thiết Lập Sơ Đồ Bàn & Khóa Bàn (US-07 & US-26 `table-service`)

1. **5.1 - 5.2 Khởi tạo sơ đồ bàn:** Tạo khu vực "Sân Vườn" và Bàn "B01" (Trạng thái ban đầu `AVAILABLE`).
2. **5.3 Xem Overview:** Lấy sơ đồ bàn toàn chi nhánh.
3. **5.4 Khóa bàn khi đón khách (Pessimistic Lock):** Thu ngân thực hiện `POST /tables/{{tableId}}/lock` tránh tranh chấp đồng thời khi có nhiều thiết bị POS hoặc khách quét QR mở bàn.
4. **5.5 Kích hoạt mở bàn:** Order Service gọi nội bộ `PUT /internal/v1/tables/{{tableId}}/status` chuyển sang `OCCUPIED`.

---

### 🔵 Phase 6: Quản Lý Đơn Hàng & Điều Phối Bếp (order-service & kitchen-service)

1. **6.1 [order-service] Tạo Đơn hàng DINE_IN tại bàn ăn B01:**
   - **Method / URL:** `POST {{orderBaseUrl}}/api/v1/orders`
   - **Headers:** `Idempotency-Key: order-create-001`, `X-User-Role: CASHIER`
   - **Body:** `{ "orderId": "{{orderId}}", "shiftId": "{{shiftId}}", "tableId": "{{tableId}}", "source": "POS", "orderType": "DINE_IN" }`
   - **Kỳ vọng:** `201 Created`. Lưu lại `orderId`.

2. **6.2 [order-service] Thêm 2 ly Trà Sữa Nồi Đất vào đơn:**
   - **Method / URL:** `POST {{orderBaseUrl}}/api/v1/orders/{{orderId}}/items`
   - **Headers:** `If-Match: "0"`, `Idempotency-Key: add-item-ts-001`
   - **Body:** `{ "variantId": "{{claypotMilkTeaProductId}}", "quantity": 2, "optionItemIds": [], "note": "Ít ngọt" }`
   - **Kỳ vọng:** `200 OK`. Cập nhật phiên bản đơn hàng sang `version: 1`, lưu `orderItemId1`.

3. **6.3 [order-service] Thêm 1 ly Trà Đào Cam Sả vào đơn:**
   - **Method / URL:** `POST {{orderBaseUrl}}/api/v1/orders/{{orderId}}/items`
   - **Headers:** `If-Match: "1"`, `Idempotency-Key: add-item-td-002`
   - **Body:** `{ "variantId": "{{peachTeaProductId}}", "quantity": 1, "optionItemIds": [], "note": "Không đá" }`
   - **Kỳ vọng:** `200 OK`. Cập nhật phiên bản đơn hàng sang `version: 2`, lưu `orderItemId2`.

4. **6.4 [order-service] Tra cứu chi tiết đơn hàng:**
   - **Method / URL:** `GET {{orderBaseUrl}}/api/v1/orders/{{orderId}}`
   - **Kỳ vọng:** `200 OK`. Kiểm tra đủ 2 dòng món, tổng tiền tạm tính, ETag `"2"`.

5. **6.5 [order-service] Gửi món sang Bếp chế biến (Send-to-Kitchen):**
   - **Method / URL:** `POST {{orderBaseUrl}}/api/v1/orders/{{orderId}}/send-to-kitchen`
   - **Headers:** `If-Match: "2"`, `Idempotency-Key: send-kitchen-001`
   - **Body:** `{ "orderItemIds": ["{{orderItemId1}}", "{{orderItemId2}}"] }`
   - **Kỳ vọng:** `202 Accepted`. Đơn hàng chuyển sang trạng thái đang chuyển vé món cho Bếp.

6. **6.6 [kitchen-service] Điều phối phân luồng món đa trạm (/internal/v1/kitchen/route-items):**
   - **Món 1 (Trà Sữa Nồi Đất):** Tự động điều phối về **Bếp Nóng** (`BEP_NONG`), máy in LAN `192.168.1.200` (nhờ Product Override P10).
   - **Món 2 (Trà Đào Cam Sả):** Tự động điều phối về **Quầy Bar** (`QUAY_BAR`), máy in LAN `192.168.1.150` (nhờ Category Mapping P5).
   - **Món 3 (Bắp Nướng Bơ):** Chưa gán danh mục, tự động rơi về **Trạm Mặc Định (Bếp Nóng)** (`BEP_NONG`, máy in LAN `192.168.1.200`).

---

### 🟢 Phase 7: Tiêu Hao Kho Sau Bán Hàng (`recipe-service` & `inventory-service`)

1. **7.1 - 7.2 Tính toán đối soát tiêu hao nguyên liệu của đơn hàng:**
   - 2 ly Trà Sữa Nồi Đất: Tiêu hao `0.06 kg` Trà + `0.3 lít` Sữa.
   - 1 ly Trà Đào Cam Sả: Tiêu hao `0.025 kg` Trà + `0.25 hộp` Đào Ngâm.
2. **7.3 Truy vấn kiểm tra thẻ kho & số dư tồn:**
   - `GET {{inventoryBaseUrl}}/api/v1/stock-balances` xác nhận mức tồn khả dụng của nguyên liệu để cảnh báo nhập hàng kịp thời.

---

### 🟡 Phase 8: In Tạm Tính, Thanh Toán & Trả Bàn (`table-service`)

1. **8.1 Khách yêu cầu tính tiền:** Chuyển trạng thái bàn sang `BILLING` (`PUT /internal/status`).
2. **8.2 Khách thanh toán hoàn tất:** Chuyển trạng thái bàn về `AVAILABLE`.
3. **8.3 Mở khóa bàn:** Thu ngân gọi `DELETE /tables/{{tableId}}/lock` giải phóng tài nguyên bàn.
4. **8.4 Kiểm tra chi tiết bàn:** Xác nhận bàn `AVAILABLE` và `isLocked: false`, sẵn sàng cho lượt khách kế tiếp.

---

### 🔴 Phase 9: Kiểm Tra Bảo Mật Vành Đai & Ngăn Chặn IDOR Đa Chi Nhánh

1. **9.1 Sai `X-Internal-Secret`:** Gọi API nội bộ với secret sai $\rightarrow$ Kỳ vọng `401 Unauthorized`.
2. **9.2 Xóa trạm mặc định:** Không cho phép xóa trạm mặc định khi chưa chuyển quyền sang trạm khác $\rightarrow$ Kỳ vọng `400 Bad Request`.
3. **9.3 Chống lọt dữ liệu chéo chi nhánh (Cross-Branch IDOR):** Nhân viên `KITCHEN` gọi trạm ở chi nhánh khác $\rightarrow$ Kỳ vọng `403 Forbidden`.
4. **9.4 Quản trị viên cấp chuỗi:** Chủ quán `OWNER` truy cập dữ liệu chi nhánh khác $\rightarrow$ Kỳ vọng `200 OK`.

---

## 🚀 4. Hướng Dẫn Thực Thi Nhanh Bằng Postman

### Bước 1: Khởi động các Microservices
Mở các cửa sổ Terminal và chạy:
```bash
# Terminal 1: Hạ tầng Docker DB & Redis
docker compose -f infra/docker-compose.yml up -d

# Terminal 2: Inventory Service (cổng 8087)
PORT=8087 .\gradlew.bat :inventory-service:bootRun

# Terminal 3: Catalog Service (cổng 8081)
.\gradlew.bat :catalog-service:bootRun

# Terminal 4: Recipe Service (cổng 8084)
.\gradlew.bat :recipe-service:bootRun

# Terminal 5: Table Service (cổng 8085)
.\gradlew.bat :table-service:bootRun

# Terminal 6: Kitchen Service (cổng 8086)
.\gradlew.bat :kitchen-service:bootRun
```

### Bước 2: Nhập vào Postman
1. Mở ứng dụng Postman $\rightarrow$ Bấm **Import**.
2. Chọn cả 2 file:
   - Collection: [E2E_Restaurant_System_Full_Flow_Postman_Collection.json](file:///d:/bf-backend-core/docs/postman/E2E_Restaurant_System_Full_Flow_Postman_Collection.json)
   - Environment: [BF_Backend_Local.postman_environment.json](file:///d:/bf-backend-core/docs/postman/BF_Backend_Local.postman_environment.json)

### Bước 3: Chạy Tự Động Toàn Bộ 39 Bước (Collection Runner)
1. Chọn Collection **"BF E2E Full Restaurant System Integration Suite (9 Phases)"**.
2. Chọn Environment **"BF_Backend_Local"**.
3. Bấm **Run collection** $\rightarrow$ Toàn bộ 39 bài test sẽ tự động thực thi tuần tự, trích xuất ID động và kiểm tra assertions tự động 100%.

---

##  5. Tiêu Chuẩn Nghiệm Thu Kỹ Thuật (Acceptance Criteria)

- [x] Đầy đủ 9 Phase kiểm thử khép kín từ nguyên liệu thô đầu vào đến bàn ăn và doanh thu.
- [x] Xác thực cơ chế **Two-Phase Atomic Execution** của `recipe-service` kết nối `catalog-service` và `inventory-service`.
- [x] Xác thực động cơ quy đổi đơn vị đo lường `UnitConversionEngine` (kg $\leftrightarrow$ g, lít $\leftrightarrow$ ml, hộp $\leftrightarrow$ miếng).
- [x] Xác thực thuật toán định tuyến trạm chế biến: `Product Override (P10)` > `Category Mapping (P5)` > `Default Station Fallback (P0)`.
- [x] Đính kèm cấu hình máy in nhiệt LAN ESC/POS (`192.168.1.200:9100` và `192.168.1.150:9100`).
- [x] Cơ chế phân quyền KDS tuân thủ nghiêm ngặt **QĐ-11**.
- [x] Vòng đời bàn ăn và cơ chế Khóa bàn (Pessimistic Locking) vận hành chuẩn xác.
- [x] 100% các microservice kế thừa `BaseGlobalExceptionHandler` và phản hồi mã lỗi chuẩn (`400`, `401`, `403`, `409`).
