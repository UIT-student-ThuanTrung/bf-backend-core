# 🗺️ Định Hướng Kiến Trúc Các Dịch Vụ Tương Lai (Roadmap Services)

## 1. Tổng Quan

Trong file cấu hình gốc [`settings.gradle`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/settings.gradle), hệ sinh thái `bf-backend-core` đã quy hoạch sẵn 10 microservices. Trong đó, ngoài 3 service đang hoạt động (`api-gateway`, `auth-service`, `catalog-service`), **7 service còn lại hiện đang ở giai đoạn khung dự án (Placeholders)**.

Tài liệu này đóng vai trò là **Bản thiết kế định hướng (Architecture Blueprint)** để các kỹ sư phát triển tiếp theo nắm được phạm vi ranh giới (Bounded Context) của từng service khi bắt đầu triển khai mã nguồn.

---

## 2. Bản Đồ Ranh Giới Nghiệp Vụ (Bounded Contexts)

```mermaid
flowchart TD
    Table["table-service\n(Sơ đồ & Trạng thái bàn)"] -->|Chọn bàn & Mở bàn| Order["order-service\n(Quản lý Đơn hàng F&B)"]
    Catalog["catalog-service\n(Thực đơn & Món ăn)"] -->|Chọn món| Order
    
    Order -->|RabbitMQ: OrderCreatedEvent| Kitchen["kitchen-service\n(Màn hình Bếp KDS)"]
    Order -->|RabbitMQ: OrderCompletedEvent| Cashflow["cashflow-service\n(Sổ quỹ & Doanh thu)"]
    
    Kitchen -->|Món chế biến xong| Recipe["recipe-service\n(Định lượng nguyên liệu)"]
    Recipe -->|Trừ nguyên liệu tiêu hao| Inventory["inventory-service\n(Tồn kho nguyên vật liệu)"]
    
    Order -.->|Dữ liệu doanh thu & order| AI["ai-service\n(Gợi ý món & Dự báo tồn kho)"]
```

---

## 3. Đặc Tả Định Hướng Từng Dịch Vụ

### 3.1. `order-service` (Dịch Vụ Đơn Hàng)
- **Cổng dự kiến:** `8082` (Đã được dành sẵn trong [`docs/RUN_GUIDE.md`](../RUN_GUIDE.md#L13)).
- **Cơ sở dữ liệu sở hữu:** **`order_db`** (Đã được tạo sẵn trong [`infra/init-databases.sql`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/infra/init-databases.sql#L4)).
- **Trách nhiệm chính:**
  - Tiếp nhận yêu cầu gọi món từ nhân viên thu ngân (Web POS) hoặc khách tự gọi tại bàn (QR Ordering).
  - Quản lý vòng đời đơn hàng: `DRAFT` → `CONFIRMED` → `IN_PROCESSING` → `COMPLETED` / `CANCELLED`.
  - Tính toán tổng tiền, thuế VAT, phí dịch vụ, và mã giảm giá.
  - Phát sự kiện nghiệp vụ (`OrderCreatedEvent`) qua RabbitMQ Exchange cho Bếp và Kế toán.

### 3.2. `kitchen-service` (Dịch Vụ Điều Phối Bếp - KDS)
- **Trách nhiệm chính:**
  - Nhận sự kiện món cần làm từ `order-service` và hiển thị trực quan trên máy tính bảng Bếp (Kitchen Display System).
  - Phân loại món theo trạm chế biến (Trạm Pha chế, Trạm Bếp nóng, Trạm Bếp nguội).
  - Cho phép đầu bếp cập nhật tiến độ (Đang nấu → Đã xong) và phát thông báo cho nhân viên phục vụ trả món.

### 3.3. `table-service` (Dịch Vụ Quản Lý Bàn Ăn)
- **Trách nhiệm chính:**
  - Quản lý sơ đồ khu vực (Tầng 1, Tầng 2, Ngoài trời) và danh sách bàn ăn.
  - Quản lý trạng thái bàn theo thời gian thực: `TRỐNG` (Available), `CÓ_KHÁCH` (Occupied), `ĐÃ_ĐẶT` (Reserved), `ĐANG_DỌN` (Cleaning).
  - Hỗ trợ nghiệp vụ chuyển bàn, gộp bàn của thu ngân.

### 3.4. `recipe-service` (Dịch Vụ Định Lượng & Công Thức)
- **Trách nhiệm chính:**
  - Định nghĩa công thức cấu thành nên món ăn (BOM - Bill of Materials).
  - Ví dụ: 1 ly "Trà Sữa Trân Châu Size L" = 150ml cốt trà + 30ml sữa đặc + 50g trân châu đen + 1 ly nhựa + 1 ống hút.
  - Quy đổi định lượng khi pha chế để gửi lệnh trừ kho sang `inventory-service`.

### 3.5. `inventory-service` (Dịch Vụ Kho Hàng & Tồn Kho)
- **Trách nhiệm chính:**
  - Quản lý danh mục nguyên vật liệu (Trà, Sữa, Cà phê, Thịt bò, ...) và đơn vị tính (kg, lít, hộp).
  - Quản lý phiếu nhập kho, xuất kho, kiểm kê hao hụt.
  - Cảnh báo tồn kho dưới ngưỡng an toàn (Low-stock alert).

### 3.6. `cashflow-service` (Dịch Vụ Sổ Quỹ & Dòng Tiền)
- **Trách nhiệm chính:**
  - Quản lý ca làm việc (Đầu ca nhận bao nhiêu tiền mặt, cuối ca kết chuyển bao nhiêu tiền).
  - Ghi nhận các phiếu Thu (Thanh toán đơn hàng) và phiếu Chi (Nhập hàng, chi phí vận hành).
  - Tích hợp cổng thanh toán trực tuyến (VietQR, VNPay, MoMo, ZaloPay).

### 3.7. `ai-service` (Dịch Vụ Trí Tuệ Nhân Tạo)
- **Trách nhiệm chính:**
  - Dự báo nhu cầu nguyên vật liệu trong ngày dựa trên lịch sử bán hàng và thời tiết.
  - Gợi ý món ăn kèm (Upsell/Cross-sell) cho thu ngân khi khách đặt món.
  - Trợ lý ảo AI tóm tắt tình hình kinh doanh cho chủ quán.

---

## 4. Nguyên Tắc Bắt Buộc Khi Triển Khai Dịch Vụ Mới

Khi bắt đầu code một service mới từ khung dự án, kỹ sư phải tuân thủ nghiêm ngặt các quy tắc kiến trúc tại [`.agent/rules/`](../../.agent/rules):
1. **Phân vùng Tenant:** Bắt buộc có cột `tenant_id` trên mọi bảng nghiệp vụ.
2. **Database-per-Service:** Khai báo database riêng trong `init-databases.sql` và cấu hình Flyway migration riêng cho service đó.
3. **OpenAPI & Gateway Route:** Khai báo `OpenApiConfig` để tự động tích hợp spec vào Swagger UI tập trung của `api-gateway`.
4. **Resilience:** Mọi kết nối mạng liên service qua REST phải có timeout budget và cơ chế retry có kiểm soát.

