# 📋 BỘ KỊCH BẢN KIỂM THỬ E2E TOÀN HỆ THỐNG (END-TO-END TEST SCENARIOS)

Tài liệu này cung cấp danh mục **Kịch bản kiểm thử chi tiết (Test Scenarios & Test Cases)** tích hợp khép kín toàn bộ hệ thống backend đa dịch vụ `bf-backend-core`.

---

## 🎯 1. Ma Trận Kịch Bản Kiểm Thử (Test Scenario Matrix)

| Mã Test Case | Tên Kịch Bản | Service Phụ Trách | Vai Trò (Role) | Mã HTTP Kỳ Vọng | Tiêu Chí Đạt (Acceptance Criteria) |
| :--- | :--- | :---: | :---: | :---: | :--- |
| **`TC-INV-01`** | Tạo nguyên liệu thô Cốt Trà Ô Long (kg $\rightarrow$ g) | `inventory-service` | `OWNER` / `STOREKEEPER` | `201 Created` | Lưu nguyên liệu, đơn vị cơ sở `kg`, quy đổi `g` (factor 0.001) |
| **`TC-INV-02`** | Tạo nguyên liệu thô Sữa Tươi Thanh Trùng (lít $\rightarrow$ ml) | `inventory-service` | `OWNER` / `STOREKEEPER` | `201 Created` | Lưu nguyên liệu, đơn vị cơ sở `lít`, quy đổi `ml` (factor 0.001) |
| **`TC-INV-03`** | Tạo nguyên liệu thô Đào Ngâm Giòn Hộp (hộp $\rightarrow$ miếng) | `inventory-service` | `OWNER` / `STOREKEEPER` | `201 Created` | Lưu nguyên liệu, đơn vị cơ sở `hộp`, quy đổi `miếng` (factor 0.125) |
| **`TC-INV-04`** | Nhập số dư kho ban đầu (Opening Stock) | `inventory-service` | `OWNER` / `STOREKEEPER` | `200 OK` / `201` | Cập nhật số dư kho ban đầu kèm giá vốn bình quân |
| **`TC-INV-05`** | Tra cứu số dư tồn kho chi nhánh | `inventory-service` | `OWNER` / `STOREKEEPER` | `200 OK` | Hiển thị chính xác số lượng tồn kho khả dụng của từng nguyên liệu |
| **`TC-CAT-01`** | Tạo Danh mục món "Trà Sữa & Trà Trái Cây" | `catalog-service` | `OWNER` | `201 Created` | Danh mục được tạo mới và cấp ID |
| **`TC-CAT-02`** | Tạo Món ăn "Trà Sữa Nồi Đất" (Đặc thù nấu nóng) | `catalog-service` | `OWNER` | `201 Created` | Món ăn gắn vào danh mục, giá bán lẻ 45.000đ |
| **`TC-CAT-03`** | Tạo Món ăn "Trà Đào Cam Sả" | `catalog-service` | `OWNER` | `201 Created` | Món ăn gắn vào danh mục, giá bán lẻ 40.000đ |
| **`TC-CAT-04`** | Tạo Món ăn kèm "Bắp Nướng Bơ" (Chưa gán trạm) | `catalog-service` | `OWNER` | `201 Created` | Món ăn độc lập phục vụ kiểm tra fallback trạm mặc định |
| **`TC-REC-01`** | Thiết lập BOM Trà Sữa Nồi Đất (Two-Phase Execution) | `recipe-service` | `OWNER` | `200 OK` | Xác thực món từ Catalog, xác thực nguyên liệu từ Inventory, lưu BOM |
| **`TC-REC-02`** | Thiết lập BOM Trà Đào Cam Sả | `recipe-service` | `OWNER` | `200 OK` | Lưu định lượng 25g Trà + 2 miếng Đào (factor 0.125) |
| **`TC-REC-03`** | Dự toán khấu trừ kho khi bán 2 phần món ăn | `recipe-service` | `OWNER` / `CASHIER` | `200 OK` | `UnitConversionEngine` quy đổi chính xác 60g $\rightarrow$ 0.06kg; 300ml $\rightarrow$ 0.3L |
| **`TC-KIT-01`** | Tạo Trạm Bếp Nóng (Default Station, LAN Printer) | `kitchen-service` | `OWNER` | `201 Created` | Trạm đầu tiên tự động thành default (`isDefault: true`), IP 192.168.1.200 |
| **`TC-KIT-02`** | Tạo Trạm Quầy Bar (LAN Printer) | `kitchen-service` | `OWNER` | `201 Created` | Tạo trạm pha chế bar, máy in LAN 192.168.1.150:9100 |
| **`TC-KIT-03`** | Lấy danh sách các trạm chế biến của chi nhánh | `kitchen-service` | `OWNER` | `200 OK` | Trả về danh sách gồm cả Bếp Nóng và Quầy Bar |
| **`TC-KIT-04`** | Gán toàn bộ Danh mục Đồ Uống $\rightarrow$ Quầy Bar | `kitchen-service` | `OWNER` | `200 OK` | Lưu quy tắc định tuyến cấp Category với Priority = 5 |
| **`TC-KIT-05`** | Gán đè riêng "Trà Sữa Nồi Đất" $\rightarrow$ Bếp Nóng | `kitchen-service` | `OWNER` | `200 OK` | Lưu quy tắc cấp Product Override với Priority = 10 (Ghi đè Category) |
| **`TC-KIT-06`** | Phân quyền nhân viên KDS vào Bếp Nóng (QĐ-11) | `kitchen-service` | `OWNER` | `200 OK` | Gán Cook vào đúng trạm Bếp Nóng trong ca làm việc |
| **`TC-KIT-07`** | Nhân viên KITCHEN đăng nhập kiểm tra trạm | `kitchen-service` | `KITCHEN` | `200 OK` | Tuân thủ QĐ-11: Nhân viên chỉ thấy duy nhất trạm Bếp Nóng |
| **`TC-KIT-08`** | Quản trị viên OWNER đăng nhập kiểm tra trạm | `kitchen-service` | `OWNER` | `200 OK` | Chủ quán thấy toàn bộ các trạm đang hoạt động của chi nhánh |
| **`TC-TAB-01`** | Khởi tạo Khu vực phòng ăn (Sân Vườn) | `table-service` | `OWNER` | `201 Created` | Khu vực bàn ăn được tạo thành công |
| **`TC-TAB-02`** | Khởi tạo Bàn ăn B01 (Ban đầu `AVAILABLE`) | `table-service` | `OWNER` | `201 Created` | Bàn ăn được tạo với trạng thái sẵn sàng đón khách, chưa khóa |
| **`TC-TAB-03`** | Lấy sơ đồ bàn toàn chi nhánh (Overview Snapshot) | `table-service` | `CASHIER` / `OWNER` | `200 OK` | Trả về cây danh mục khu vực cùng trạng thái thực tế từng bàn |
| **`TC-TAB-04`** | Thu ngân khóa bàn khi xếp chỗ (Pessimistic Lock) | `table-service` | `CASHIER` | `200 OK` | Bàn chuyển `isLocked: true`, ngăn chặn mở trùng bàn |
| **`TC-TAB-05`** | [Internal] Cập nhật trạng thái bàn sang `OCCUPIED` | `table-service` | System (Internal) | `200 OK` | Order Service chuyển bàn sang trạng thái đang có khách phục vụ |
| **`TC-ORD-01`** | Tạo Đơn hàng DINE_IN tại Bàn B01 | `order-service` | `CASHIER` | `201 Created` | Tạo đơn hàng mới gắn với bàn ăn, nguồn POS, lưu mã `orderId` |
| **`TC-ORD-02`** | Thêm món Trà Sữa Nồi Đất vào đơn | `order-service` | `CASHIER` | `200 OK` | Thêm 2 ly Trà Sữa Nồi Đất, cập nhật phiên bản ETag `If-Match` |
| **`TC-ORD-03`** | Thêm món Trà Đào Cam Sả vào đơn | `order-service` | `CASHIER` | `200 OK` | Thêm 1 ly Trà Đào Cam Sả, kiểm tra danh mục món |
| **`TC-ORD-04`** | Tra cứu chi tiết đơn hàng trước khi gửi bếp | `order-service` | `CASHIER` | `200 OK` | Kiểm tra đầy đủ 2 dòng món, tổng tiền tạm tính |
| **`TC-ORD-05`** | Bắn đơn sang Bếp chế biến (Send-to-Kitchen) | `order-service` | `CASHIER` | `202 Accepted` | Gửi mảng `orderItemIds` sang Kitchen Service, kích hoạt outbox |
| **`TC-ORD-06`** | [Internal] Điều phối phân luồng món đa trạm Bếp Nóng & Bar | `kitchen-service` | System (Internal) | `200 OK` | Món 1 về Bếp Nóng (P10), Món 2 về Bar (P5), Món 3 về Bếp Nóng (Default) |
| **`TC-INV-06`** | Đối soát thẻ kho & số dư tồn sau bán hàng | `inventory-service` | `STOREKEEPER` | `200 OK` | Xác nhận số dư nguyên liệu giảm đúng theo định lượng thực tế |
| **`TC-TAB-06`** | [Internal] In hóa đơn tạm tính $\rightarrow$ `BILLING` | `table-service` | System (Internal) | `200 OK` | Trạng thái bàn chuyển sang đang in hóa đơn kiểm tra |
| **`TC-TAB-07`** | [Internal] Khách thanh toán xong $\rightarrow$ `AVAILABLE` | `table-service` | System (Internal) | `200 OK` | Trạng thái bàn quay về sẵn sàng đón khách mới |
| **`TC-TAB-08`** | Giải phóng khóa bàn ăn (Unlock bàn) | `table-service` | `CASHIER` | `200 OK` | Bàn giải phóng cờ `isLocked: false` |
| **`TC-TAB-09`** | Kiểm tra chi tiết bàn sau khi hoàn tất chu kỳ | `table-service` | `CASHIER` / `OWNER` | `200 OK` | Xác nhận bàn sạch sẽ, `status: AVAILABLE`, `isLocked: false` |
| **`TC-SEC-01`** | Gọi API nội bộ với Secret sai | `kitchen-service` | Unauthorized Client | `401 Unauthorized` | Chặn đứng truy cập không hợp lệ vào cổng nội bộ liên dịch vụ |
| **`TC-SEC-02`** | Thử xóa Trạm Chế Biến Mặc Định | `kitchen-service` | `OWNER` | `400 Bad Request` | Báo lỗi không thể xóa trạm mặc định khi chưa có trạm thay thế |
| **`TC-SEC-03`** | Nhân viên KITCHEN truy cập chi nhánh khác (IDOR) | `kitchen-service` | `KITCHEN` (Branch A) | `403 Forbidden` | Chặn tuyệt đối rò rỉ dữ liệu hoặc thao tác chéo chi nhánh |
| **`TC-SEC-04`** | Quản trị viên OWNER kiểm tra chi nhánh khác | `kitchen-service` | `OWNER` (Toàn chuỗi) | `200 OK` | Cho phép chủ thương hiệu truy cập dữ liệu giữa các chi nhánh |

---

## 🛠️ 2. Hướng Dẫn Thực Thi Kịch Bản (3 Cách)

### Cách 1: Chạy Tự Động Toàn Bộ Qua CLI Runner (Khuyến nghị cho Developer)
Dự án đã có sẵn script thực thi tự động độc lập không cần cài đặt thêm thư viện:
```bash
node tools/run_e2e_scenarios.js
```
Script sẽ tự động chạy tuần tự từ `TC-INV-01` đến `TC-SEC-04`, trích xuất các ID sinh ra để truyền tiếp vào các bước sau và in bảng kết quả `[PASS] / [FAIL]` trực tiếp trên Terminal.

---

### Cách 2: Chạy Tự Động Trong Postman (Collection Runner)
1. Mở Postman $\rightarrow$ **Import**:
   - Collection: [E2E_Restaurant_System_Full_Flow_Postman_Collection.json](file:///d:/bf-backend-core/docs/postman/E2E_Restaurant_System_Full_Flow_Postman_Collection.json)
   - Environment: [BF_Backend_Local.postman_environment.json](file:///d:/bf-backend-core/docs/postman/BF_Backend_Local.postman_environment.json)
2. Chọn Collection $\rightarrow$ Chọn Environment **"BF_Backend_Local"** $\rightarrow$ Bấm **Run Collection** $\rightarrow$ Toàn bộ 39 bài test sẽ tự chạy trong 1 click.

---

### Cách 3: Kiểm Thử Thủ Công Từng Bước (Manual / cURL Walkthrough)

Dưới đây là chi tiết dữ liệu mẫu và câu lệnh cURL cho từng cụm nghiệp vụ chính:

#### 1. Tạo Nguyên Liệu Kho & Nhập Tồn Đầu Kỳ:
```bash
# 1. Tạo Cốt Trà Ô Long
curl -X POST http://localhost:8087/api/v1/ingredients \
  -H "X-Internal-Secret: bf-internal-secret-token-2026" \
  -H "X-Tenant-Id: 11111111-1111-1111-1111-111111111111" \
  -H "X-Branch-Id: 22222222-2222-2222-2222-222222222222" \
  -H "X-User-Id: 00000000-0000-0000-0000-000000000004" \
  -H "X-User-Role: OWNER" \
  -H "Content-Type: application/json" \
  -d '{
    "ingredientCode": "TRA_OLONG_01",
    "name": "Cốt Trà Ô Long Đặc Biệt",
    "baseUnit": "kg",
    "groupName": "Trà & Cốt Pha Chế",
    "minStock": 5.0,
    "units": [{ "unitName": "g", "factorToBase": 0.001 }],
    "allowDuplicateName": true,
    "kind": "RAW"
  }'

# 2. Nhập số dư đầu kỳ (Opening Stock)
curl -X POST http://localhost:8087/api/v1/ingredients/<RAW_TEA_ID>/opening-stock \
  -H "X-Internal-Secret: bf-internal-secret-token-2026" \
  -H "X-Tenant-Id: 11111111-1111-1111-1111-111111111111" \
  -H "X-Branch-Id: 22222222-2222-2222-2222-222222222222" \
  -H "X-User-Id: 00000000-0000-0000-0000-000000000004" \
  -H "X-User-Role: OWNER" \
  -H "Content-Type: application/json" \
  -d '{
    "confirmKey": "11111111-2222-3333-4444-555555555551",
    "quantity": 20.0,
    "unitCost": 150000.0
  }'
```

#### 2. Thiết Lập Công Thức Định Lượng (BOM):
```bash
curl -X POST http://localhost:8084/api/v1/recipes/products/<PRODUCT_ID> \
  -H "X-Tenant-Id: 11111111-1111-1111-1111-111111111111" \
  -H "X-Branch-Id: 22222222-2222-2222-2222-222222222222" \
  -H "X-User-Id: 00000000-0000-0000-0000-000000000001" \
  -H "X-User-Role: OWNER" \
  -H "Content-Type: application/json" \
  -d '{
    "items": [
      { "rawMaterialId": "<RAW_TEA_ID>", "quantity": 30.0, "unit": "g" },
      { "rawMaterialId": "<RAW_MILK_ID>", "quantity": 150.0, "unit": "ml" }
    ]
  }'
```

#### 3. Quản Lý Đơn Hàng Tại POS (order-service :8082):
```bash
# 3.1 Tạo đơn hàng DINE_IN tại bàn B01
curl -X POST http://localhost:8082/api/v1/orders \
  -H "X-Internal-Secret: bf-internal-secret-token-2026" \
  -H "X-Tenant-Id: 11111111-1111-1111-1111-111111111111" \
  -H "X-Branch-Id: 22222222-2222-2222-2222-222222222222" \
  -H "X-User-Id: 00000000-0000-0000-0000-000000000003" \
  -H "X-User-Role: CASHIER" \
  -H "Idempotency-Key: order-create-001" \
  -H "Content-Type: application/json" \
  -d '{
    "orderId": "aaaaaaaa-1111-2222-3333-444444444444",
    "shiftId": "00000000-0000-0000-0000-000000000001",
    "tableId": "<TABLE_ID>",
    "source": "POS",
    "orderType": "DINE_IN"
  }'

# 3.2 Thêm món Trà Sữa Nồi Đất vào đơn
curl -X POST http://localhost:8082/api/v1/orders/aaaaaaaa-1111-2222-3333-444444444444/items \
  -H "X-Internal-Secret: bf-internal-secret-token-2026" \
  -H "X-Tenant-Id: 11111111-1111-1111-1111-111111111111" \
  -H "X-Branch-Id: 22222222-2222-2222-2222-222222222222" \
  -H "X-User-Id: 00000000-0000-0000-0000-000000000003" \
  -H "X-User-Role: CASHIER" \
  -H "If-Match: \"0\"" \
  -H "Idempotency-Key: add-item-001" \
  -H "Content-Type: application/json" \
  -d '{
    "variantId": "<CLAYPOT_MILK_TEA_ID>",
    "quantity": 2,
    "optionItemIds": [],
    "note": "Ít ngọt"
  }'

# 3.3 Bắn đơn sang Bếp chế biến (Send-to-Kitchen)
curl -X POST http://localhost:8082/api/v1/orders/aaaaaaaa-1111-2222-3333-444444444444/send-to-kitchen \
  -H "X-Internal-Secret: bf-internal-secret-token-2026" \
  -H "X-Tenant-Id: 11111111-1111-1111-1111-111111111111" \
  -H "X-Branch-Id: 22222222-2222-2222-2222-222222222222" \
  -H "X-User-Id: 00000000-0000-0000-0000-000000000003" \
  -H "X-User-Role: CASHIER" \
  -H "If-Match: \"1\"" \
  -H "Idempotency-Key: send-kitchen-001" \
  -H "Content-Type: application/json" \
  -d '{
    "orderItemIds": ["<ORDER_ITEM_ID>"]
  }'
```

#### 4. Điều Phối Đơn Hàng Sang Bếp & Quầy Bar (Liên Dịch Vụ):
```bash
curl -X POST http://localhost:8086/internal/v1/kitchen/route-items \
  -H "X-Internal-Secret: bf-internal-secret-token-2026" \
  -H "X-Tenant-Id: 11111111-1111-1111-1111-111111111111" \
  -H "X-Branch-Id: 22222222-2222-2222-2222-222222222222" \
  -H "Content-Type: application/json" \
  -d '{
    "items": [
      {
        "orderItemId": "11111111-0000-0000-0000-000000000001",
        "productId": "<CLAYPOT_MILK_TEA_ID>",
        "categoryId": "<DRINK_CAT_ID>",
        "productName": "Trà Sữa Nồi Đất (Product Override)",
        "quantity": 2,
        "note": "Ít ngọt"
      },
      {
        "orderItemId": "11111111-0000-0000-0000-000000000002",
        "productId": "<PEACH_TEA_ID>",
        "categoryId": "<DRINK_CAT_ID>",
        "productName": "Trà Đào Cam Sả (Category Mapping)",
        "quantity": 1,
        "note": "Không đá"
      },
      {
        "orderItemId": "11111111-0000-0000-0000-000000000003",
        "productId": "<UNMAPPED_DISH_ID>",
        "categoryId": "eeeeeeee-eeee-eeee-eeee-eeeeeeeeeeee",
        "productName": "Bắp Nướng Bơ (Default Fallback)",
        "quantity": 1
      }
    ]
  }'
```
- **Kỳ vọng phản hồi (`200 OK`):**
  - Món 1: Điều phối vào `BEP_NONG`, máy in `192.168.1.200:9100`.
  - Món 2: Điều phối vào `QUAY_BAR`, máy in `192.168.1.150:9100`.
  - Món 3: Điều phối vào `BEP_NONG` (Trạm mặc định).
