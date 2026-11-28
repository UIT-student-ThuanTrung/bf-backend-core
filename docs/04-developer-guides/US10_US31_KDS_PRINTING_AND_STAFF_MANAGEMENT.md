# Tài liệu Kỹ thuật: Phân quyền Chi nhánh, KDS Tiếp nhận vé & Hệ thống In ấn POS (US-10 & US-31)

Tài liệu này cung cấp hướng dẫn toàn diện về kiến trúc, cơ chế hoạt động, lược đồ cơ sở dữ liệu, danh sách API và bộ kịch bản kiểm thử cho các phân hệ:
1. **Phân quyền Nhân viên & Gán Chi nhánh tự động/thủ công** (`auth-service`, `api-gateway`, `common-library`).
2. **KDS Tiếp nhận vé, Đồng bộ rớt mạng & Xử lý cảnh báo Hủy/Sửa món** (US-10, `kitchen-service`).
3. **Quản lý Máy in, Định dạng ESC/POS - TSPL, Hàng đợi In, Khóa chống in trùng & Chuyển hướng dự phòng Failover** (US-31, `kitchen-service`).
4. **In Bill tạm tính, Hóa đơn thanh toán & Bảo vệ két tiền** (US-31, `order-service` + `kitchen-service`).

---

## 1. Phân quyền Nhân viên & Quản lý Chi nhánh (Staff & Multi-branch RBAC)

### 1.1. Nguyên tắc nghiệp vụ
- **Chủ quán (`OWNER`)**: Có toàn quyền trên tất cả chi nhánh thuộc tenant. Có thể tạo tài khoản nhân viên và chỉ định trực tiếp chi nhánh hoặc để trống (`branchId = null`) để Quản lý gán sau.
- **Quản lý (`MANAGER`)**:
  - Khi Quản lý đăng nhập, JWT mang `branch_id` của chi nhánh mà Quản lý trực thuộc.
  - Khi Quản lý tạo nhân viên mới: Nếu không truyền `branchId`, hệ thống tự động gán `branchId` của chính Quản lý đang thao tác.
  - Quản lý chỉ được phép tạo hoặc phân công nhân viên vào đúng chi nhánh mình quản lý, không được gán sang chi nhánh khác (chặn với mã `403 Forbidden`).
- **Gán chi nhánh linh hoạt**:
  - Hỗ trợ API `PUT /api/v1/auth/staffs/{staffId}/branch` cho phép Quản lý hoặc Chủ quán gán/chuyển chi nhánh làm việc cho nhân viên.

### 1.2. Lược đồ Cơ sở dữ liệu (`auth_db`)
- Bổ sung cột `branch_id` vào bảng `users`:
  ```sql
  ALTER TABLE users ADD COLUMN IF NOT EXISTS branch_id UUID REFERENCES branches(id) ON DELETE SET NULL;
  CREATE INDEX IF NOT EXISTS idx_users_branch ON users (tenant_id, branch_id);
  ```

### 1.3. Cơ chế Enrich Context tại `api-gateway`
- `JwtAuthGlobalFilter` đọc claim `branch_id` từ JWT token và nạp vào header nội bộ `X-Branch-Id`.
- Nếu token chưa có `branch_id` (trường hợp token cũ hoặc tài khoản chưa gán cứng chi nhánh), Gateway giữ lại `X-Branch-Id` do client gửi lên hoặc fallback về chi nhánh mặc định của tenant.

---

## 2. KDS Tiếp nhận vé & Đồng bộ (US-10)

### 2.1. Tiếp nhận vé & Điều hướng khu vực (Area Routing)
- Khi đơn hàng được tạo hoặc thanh toán từ POS, `order-service` gọi `kitchen-service` để sinh `KitchenTicket`.
- Món ăn được điều hướng vào trạm chế biến (Bếp Nóng, Bếp Lạnh, Quầy Bar) dựa theo cấu hình ưu tiên (theo món hoặc nhóm món).
- **Quy định QĐ-11 (Bảo mật trạm bếp)**:
  - Nhân viên Bếp khi truy cập KDS phải được phân công vào đúng khu vực chế biến (`prepAreaId`).
  - Nếu nhân viên cố truy cập trạm của khu vực khác, hệ thống từ chối với mã `403 Forbidden`.

### 2.2. Đồng bộ rớt mạng (Reconnect Resync)
- Endpoint: `GET /api/v1/kitchen/stations/{prepAreaId}/sync?lastSequenceNo={no}`.
- Khi KDS mất mạng và kết nối lại, hệ thống trả về toàn bộ vé chưa hoàn tất (`QUEUED`, `IN_PROGRESS`, `READY`) kèm sequence number mới nhất để KDS render lại chính xác mà không mất dữ liệu.

### 2.3. Vòng đời món ăn (Kitchen Item Lifecycle)
- Luồng trạng thái chuẩn: `QUEUED` $\rightarrow$ `IN_PROGRESS` $\rightarrow$ `DONE` $\rightarrow$ `SERVED`.
- Mọi hành động nhảy cóc hoặc đảo ngược (ví dụ từ `SERVED` quay lại `IN_PROGRESS`) đều bị chặn với mã `400 Bad Request`.
- Món bị Hủy/Sửa khi đang chế biến sẽ bật cờ cảnh báo trên KDS. Đầu bếp bắt buộc phải gọi API `POST /api/v1/kitchen/items/{itemId}/acknowledge-alert` để xác nhận đã dừng làm món trước khi tiếp tục.

---

## 3. Hệ thống In ấn POS, Thermal ESC/POS, TSPL & Failover (US-31)

### 3.1. Quản lý Máy in phần cứng (`branch_printers`)
- Mỗi chi nhánh có thể cấu hình nhiều máy in với vai trò khác nhau (`KITCHEN`, `BAR`, `CASHIER`).
- Hỗ trợ các giao thức kết nối: `LAN` (yêu cầu IP + Port), `USB`, `BLUETOOTH`.
- Mỗi máy in chính có thể ghép cặp với một máy in dự phòng (`fallbackPrinterId`) kèm cờ `autoFailover = true`.

### 3.2. Bộ định dạng lệnh in (Print Formatters)
- **Thermal ESC/POS (Khổ 58mm & 80mm)**:
  - Tự động wrap dòng chữ, in đậm, căn giữa, kẻ đường phân cách nét đứt, cắt giấy tự động (`GS V 66 0`).
  - Lệnh bung két tiền: `ESC p 0 25 250` (`1B 70 00 19 FA`).
- **TSPL Protocol (Tem dán ly trà sữa / cafe)**:
  - Tạo nhãn dán ly với mã vạch, tên món, độ ngọt, mức đá, topping, mã đơn hàng và số thứ tự ly (ví dụ `Ly 1/3`).

### 3.3. Hàng đợi In (Print Queue) & Khóa Redis chống in trùng
- Khi phát sinh lệnh in, hệ thống tạo bản ghi `PrintJob` ở trạng thái `QUEUED`.
- **Khóa Redis chống in trùng**:
  - Khi thiết bị POS hoặc Print Bridge chuẩn bị in, nó phải gọi `POST /api/v1/print/jobs/{jobId}/claim` kèm định danh `deviceId`.
  - Hệ thống sử dụng Redis Key `lock:print-job:{jobId}` với TTL để đảm bảo chỉ duy nhất 1 máy POS được xử lý lệnh in này. Máy thứ hai cố tình claim sẽ nhận mã `409 Conflict`.

### 3.4. Xử lý lỗi in & Chuyển hướng dự phòng (Failover Reroute)
- Nếu máy in gặp sự cố (kẹt giấy, hết giấy, mất kết nối), client gọi `PATCH /api/v1/print/jobs/{jobId}/fail`.
- Trạng thái lệnh chuyển thành `FAILED`.
- Client hoặc hệ thống tự động gọi `POST /api/v1/print/jobs/{jobId}/reroute` để điều hướng toàn bộ nội dung in sang `fallbackPrinterId`. Hệ thống tự động re-render dữ liệu in phù hợp với khổ giấy của máy in dự phòng.
- Sau khi in thành công, client gọi `PATCH /api/v1/print/jobs/{jobId}/ack` để hoàn tất và lưu vết audit log.

### 3.5. Bảo vệ Két tiền thủ công & Tự động
- **In Bill tạm tính (`PRE_BILL`)**: Nghiêm cấm bung két tiền (`cashDrawerOpen = false`) để tránh thất thoát khi khách chưa thanh toán.
- **In Hóa đơn thanh toán (`RECEIPT`)**: Nếu khách thanh toán tiền mặt (`CASH`), hệ thống cho phép bung két tiền nếu máy in được bật tính năng két tiền (`cashDrawerEnabled = true`).
- **Mở két thủ công**: Cho phép mở két tại `POST /api/v1/print/cash-drawer/open` nhưng bắt buộc phải có lý do (`reason`) và được ghi vết vào `print_audit_logs`.

---

## 4. Danh mục API chính

| Nhóm | Method | Đường dẫn API | Quyền tối thiểu | Mô tả |
| :--- | :--- | :--- | :--- | :--- |
| **Auth** | `POST` | `/api/v1/auth/staffs` | `OWNER`, `MANAGER` | Tạo tài khoản nhân viên (tự gắn chi nhánh của Manager) |
| **Auth** | `PUT` | `/api/v1/auth/staffs/{staffId}/branch` | `OWNER`, `MANAGER` | Gán hoặc chuyển chi nhánh làm việc cho nhân viên |
| **KDS** | `POST` | `/api/v1/kitchen/stations/{prepAreaId}/heartbeat` | `KITCHEN` | Gửi nhịp tim giữ kết nối trạm KDS Online |
| **KDS** | `GET` | `/api/v1/kitchen/stations/{prepAreaId}/sync` | `KITCHEN` | Đồng bộ dữ liệu vé khi KDS kết nối lại |
| **KDS** | `PATCH`| `/api/v1/kitchen/items/{itemId}/status` | `KITCHEN` | Cập nhật tiến độ món (`IN_PROGRESS`, `DONE`) |
| **KDS** | `POST` | `/api/v1/kitchen/items/{itemId}/acknowledge-alert` | `KITCHEN` | Xác nhận cảnh báo món bị hủy hoặc sửa |
| **Print**| `POST` | `/api/v1/print/printers` | `OWNER` | Tạo cấu hình máy in phần cứng mới |
| **Print**| `PUT` | `/api/v1/print/printers/{id}` | `OWNER` | Cập nhật máy in và ghép cặp máy in dự phòng |
| **Print**| `GET` | `/api/v1/print/printers` | `OWNER`, `MANAGER`, `CASHIER` | Lấy danh sách máy in của chi nhánh |
| **Print**| `POST` | `/api/v1/print/printers/{id}/test` | `OWNER` | In phiếu kiểm tra kết nối máy in |
| **Print**| `POST` | `/api/v1/print/jobs/{jobId}/claim` | `CASHIER` | Khóa nhận lệnh in chống in trùng bằng Redis |
| **Print**| `PATCH`| `/api/v1/print/jobs/{jobId}/fail` | `CASHIER` | Báo cáo lỗi in (kẹt giấy, mất mạng) |
| **Print**| `POST` | `/api/v1/print/jobs/{jobId}/reroute` | `CASHIER` | Chuyển hướng lệnh in sang máy in dự phòng |
| **Print**| `PATCH`| `/api/v1/print/jobs/{jobId}/ack` | `CASHIER` | Xác nhận lệnh in đã in hoàn tất (`PRINTED`) |
| **Print**| `POST` | `/api/v1/print/cash-drawer/open` | `OWNER`, `MANAGER`, `CASHIER` | Mở két tiền thủ công có ghi Audit Log |
| **Order**| `POST` | `/api/v1/orders/{orderId}/print/pre-bill` | `CASHIER` | In phiếu tạm tính (chặn mở két tiền) |
| **Order**| `POST` | `/api/v1/orders/{orderId}/print/receipt` | `CASHIER` | In hóa đơn thanh toán (mở két khi trả tiền mặt) |

---

## 5. Kịch bản Kiểm thử Tự động Postman (100% Pass)

File kịch bản: `docs/postman/US10_US31_KDS_AND_PRINTING_SCENARIOS.postman_collection.json`  
Environment: `docs/postman/BF_CORE_LOCAL.postman_environment.json`

Bộ kịch bản bao gồm 8 thư mục với 40 requests và 38 assertions kiểm tra toàn diện:
1. `0. Setup & Authentication`: Đăng ký quán, đăng nhập Chủ quán, tạo tài khoản Bếp/Thu ngân, đăng nhập lấy JWT token theo từng vai trò, tạo khu vực chế biến Bếp Nóng và gán nhân viên.
2. `1. US-10: KDS Station Health & Heartbeat`: Gửi nhịp tim định kỳ, kiểm tra trạm bếp Online.
3. `2. US-10: KDS Ticket Reception, Reconnect Sync & Alerts`: Đồng bộ vé sau rớt mạng, lọc vé theo khu vực, Thu ngân xem toàn bộ vé đơn hàng, xác nhận cảnh báo hủy/sửa món, luồng chuyển đổi trạng thái món `IN_PROGRESS` $\rightarrow$ `DONE` $\rightarrow$ `SERVED`.
4. `3. US-31: Hardware Printer Management`: Tạo máy in Bếp chính (LAN 80mm), máy in Bar phụ (LAN 80mm), cập nhật ghép cặp failover, tra cứu danh sách máy in, bắn lệnh in test.
5. `4. US-31: Ticket & Cup Label Printing`: Bắn lệnh in phiếu chế biến bếp Thermal ESC/POS và in tem dán ly TSPL.
6. `5. US-31: Bill Tạm Tính, Hóa Đơn & Bảo Vệ Két Tiền`: In Bill tạm tính (chặn két tiền), in hóa đơn thanh toán (mở két tiền khi trả CASH), mở két tiền thủ công có ghi log.
7. `6. US-31: Print Queue, Redis Claim Lock & Failover`: Tra cứu hàng đợi, POS-01 claim lệnh in (khóa Redis), POS-01 báo kẹt giấy (FAILED), chuyển hướng lệnh in sang máy in dự phòng (Reroute), xác nhận in thành công (PRINTED), tra cứu nhật ký kiểm toán in (`print_audit_logs`).
8. `7. Negative Test Cases & Security Guards`:
   - 7.1: Nhân viên bếp truy cập trạm chưa được phân công $\rightarrow$ `403 Forbidden` (QĐ-11).
   - 7.2: Thu ngân cố tình cấu hình tạo máy in $\rightarrow$ `403 Forbidden`.
   - 7.3: POS-02 cố tình claim lệnh in đã bị POS-01 khóa $\rightarrow$ `409 Conflict`.
   - 7.4: Mở két tiền thủ công nhưng để trống lý do $\rightarrow$ `400 Bad Request`.
   - 7.5: Chuyển trạng thái món sai thứ tự luồng $\rightarrow$ `400 Bad Request`.
   - 7.6: Xác nhận cảnh báo cho món không tồn tại $\rightarrow$ `404 Not Found`.

**Kết quả chạy thực tế với Newman CLI**:
```text
┌─────────────────────────┬────────────────────┬───────────────────┐
│                         │           executed │            failed │
├─────────────────────────┼────────────────────┼───────────────────┤
│              iterations │                  1 │                 0 │
│                requests │                 40 │                 0 │
│            test-scripts │                 29 │                 0 │
│              assertions │                 38 │                 0 │
└─────────────────────────┴────────────────────┴───────────────────┘
Total run duration: 12.0s
All 38/38 assertions PASS (100%).
```
