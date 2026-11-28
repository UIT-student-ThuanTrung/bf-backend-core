# KẾ HOẠCH TRIỂN KHAI KỸ THUẬT: US-31 (EP03)
## In Phiếu Chế Biến, Tem Ly, Bill Tạm Tính Và Hóa Đơn

> **Mã User Story:** US-31 (`#101`)
> **Nhánh Git:** `feature/us-31-pos-printing-and-printers`
> **Epic:** EP03 - Bán hàng tại POS & Quản lý bàn
> **Nền tảng:** Web POS + Máy in nhiệt (LAN / USB / Bluetooth, khổ 58/80mm, Tem ly 40x30/50x30mm)
> **Yêu cầu phi chức năng:** NFR-09 (Tablet Android/iPad, Chrome/Safari, màn hình KDS cảm ứng, máy in nhiệt 58/80mm)
> **Stack công nghệ:** Spring Boot (REST/HTTP) + PostgreSQL + Spring WebSocket STOMP (`SimpleBroker`) + Redis (`StringRedisTemplate` Distributed Lock chống in trùng, có fallback cục bộ an toàn — không dùng RabbitMQ)

---

## 1. Kiến trúc Hybrid Print Hub (Cloud Backend <-> Phần cứng tại quán)
- **`order-service`** sở hữu dữ liệu tài chính để định dạng chuẩn xác **Bill tạm tính (`PRE_BILL`)** và **Hóa đơn (`RECEIPT`)** (khổ 58/80mm, tiền khách đưa/thối lại, chỉ chèn lệnh mở két `ESC p` khi là hóa đơn bản gốc thanh toán tiền mặt `CASH`), đồng thời có thể đẩy lệnh sang Print Hub.
- **`kitchen-service` (Branch Print Hub)** quản lý tập trung cấu hình máy in (`branch_printers`), hàng đợi lệnh in bền vững (`print_jobs`), nhật ký kiểm toán (`print_audit_logs`), engine render 4 loại chứng từ (`ThermalPrintFormatter`: ESC/POS 58/80mm, TSPL tem ly tách từng ly `1/N`, HTML `@page` fallback cho Chrome/Safari/iPad), khóa chống in trùng bằng Redis (`PrintDispatchLockService`), và kênh WebSocket STOMP:
  - `/topic/tenants/{tenantId}/branches/{branchId}/print-jobs` (đẩy lệnh in tới Local Print Bridge / Web POS)
  - `/topic/tenants/{tenantId}/branches/{branchId}/print-alerts` (cảnh báo lỗi máy in & gợi ý máy in dự phòng)

## 2. Tóm tắt thay đổi kỹ thuật
- **Flyway `V5__us31_printers_jobs_and_audit_logs.sql`:** Tạo 3 bảng `branch_printers`, `print_jobs`, `print_audit_logs`.
- **Quản lý Máy in (`/api/v1/print/printers`):** CRUD cấu hình `LAN`/`USB`/`BLUETOOTH`, khổ `MM_58`/`MM_80`/`LABEL_40X30`/`LABEL_50X30`, giao thức `ESC_POS`/`TSPL`/`ZPL`/`HTML`, `cashDrawerEnabled`, `fallbackPrinterId`, `autoFailover`, `POST /{id}/test`.
- **4 loại chứng từ & Mở két tiền:**
  - `POST /api/v1/kitchen/tickets/{ticketId}/print` (Phiếu chế biến + tự nhận diện `BẢN IN LẠI` + audit log)
  - `POST /api/v1/kitchen/tickets/{ticketId}/print-labels` (Tem ly tách theo từng ly `1/N`, `2/N` chuẩn TSPL/ESC-POS/HTML)
  - `GET`/`POST /api/v1/orders/{orderId}/print/pre-bill` & `/receipt` (Bill tạm tính & Hóa đơn 58/80mm, bảo vệ két tiền không mở khi tạm tính hoặc in lại)
  - `POST /api/v1/print/cash-drawer/open` (Mở két thủ công có audit log `DRAWER_OPENED`)
- **Hàng đợi lỗi, Chống in trùng & Máy in dự phòng (`/api/v1/print`):**
  - `POST /jobs/{id}/claim` (Redis TTL lock chống in đúp)
  - `PATCH /jobs/{id}/ack` (`PRINTED`) & `PATCH /jobs/{id}/fail` (giữ hàng đợi `FAILED`, cập nhật sức khỏe máy in, phát cảnh báo POS, tự động failover nếu bật `autoFailover`)
  - `POST /jobs/{id}/retry` & `POST /jobs/{id}/reroute` (chuyển máy dự phòng và tự re-render lại theo khổ giấy 58/80mm từ `render_model_json`)
  - `GET /audit-logs` (Tra cứu nhật ký in, in lại, lỗi và mở két tiền)
- **`api-gateway`:** Mở rộng route `/api/v1/print/**` $\rightarrow$ `kitchen-service` và thêm `Kitchen Service` vào Swagger UI.
