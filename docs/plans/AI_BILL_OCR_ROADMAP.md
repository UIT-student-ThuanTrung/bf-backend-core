# Kế hoạch triển khai OCR hóa đơn nhập kho

Mục tiêu là cho phép nhân viên kho chụp hóa đơn, rà soát dữ liệu Gemini trích xuất rồi lưu thành phiếu nhập nháp. `ai-service` thực hiện OCR và kiểm tra số học. `inventory-service` sở hữu nhà cung cấp, nguyên liệu, tệp đính kèm, phiếu nhập và nghiệp vụ xác nhận.

## Phase 0 — Chốt baseline Gemini

Commit `e79b20f` đã có PoC trích xuất từ ảnh, kiểm tra số học và benchmark. Trước khi mở API cho ứng dụng, chạy benchmark Gemini thật với 10–30 ảnh đã khử thông tin nhạy cảm và có dữ liệu chuẩn. Tập mẫu cần có hóa đơn mờ, nghiêng, nhiều dòng, có thuế hoặc chiết khấu và trường hợp thiếu tổng tiền. Lưu phiên bản model và prompt cùng điểm chính xác tổng tiền, số dòng, tỷ lệ lỗi và p50/p95. Ghi thêm kết quả rà soát thủ công đối với tên hàng, số lượng và đơn giá. [Bộ mẫu Phase 0](../../ai-service/poc-samples/README.md)

**Điều kiện chuyển phase** — Có báo cáo baseline, nhóm thống nhất ngưỡng chất lượng và xác định trường hợp giao diện cần yêu cầu người dùng kiểm tra lại.

## Phase 1 — API OCR có xác thực

- Mở API trích xuất ảnh qua gateway cho `OWNER` và `STOREKEEPER`, lấy tenant từ JWT và kiểm tra quyền trước khi gửi ảnh sang Gemini. Chạy đồng thời với kho trên cổng riêng khi tích hợp. Giới hạn endpoint PoC và benchmark trong môi trường local.
- Chuẩn hóa DTO và mã lỗi cho ảnh không hợp lệ, dữ liệu đọc thiếu, chênh lệch số học, timeout và quá hạn mức. Trường không đọc được giữ giá trị thiếu và kèm cảnh báo để người dùng kiểm tra. Model và timeout do server cấu hình.
- Bổ sung test hợp đồng API, kiểm tra JWT và cách ly tenant, kiểm thử với Gemini giả lập cho phản hồi sai schema, ảnh vượt giới hạn và lỗi upstream.

**Điều kiện chuyển phase** — Gateway và AI service chạy cùng inventory service. Người dùng có quyền nhận được bản trích xuất từ ảnh hợp lệ, còn ảnh lỗi trả mã lỗi nhất quán và request ngoài tenant bị chặn.

## Phase 2 — Rà soát và lưu phiếu nhập nháp

Mở `/bill-receipt/index.html` trên gateway đã chạy để đăng nhập bằng OWNER hoặc STOREKEEPER, chụp hoặc chọn ảnh, rồi rà soát kết quả trước khi lưu. Đặt `INVENTORY_SERVICE_URL` trên gateway trỏ tới inventory service và `INVENTORY_ATTACHMENTS_DIR` trên inventory service trỏ tới thư mục lưu ảnh. Màn hình dùng giới hạn ảnh 5 MiB của kho.

- Tích hợp luồng chụp hoặc tải ảnh, gọi OCR và hiển thị dữ liệu có thể sửa. Tra cứu nhà cung cấp và nguyên liệu trong cùng tenant qua API hiện có của inventory. Yêu cầu người dùng chọn khi có nhiều kết quả hoặc thiếu đơn vị tính và quy cách quy đổi.
- Gọi API đính kèm và tạo phiếu nháp của inventory sau khi người dùng rà soát. Tái sử dụng `Idempotency-Key` khi gửi lại cùng thao tác tạo nháp. Tiếp tục xác nhận qua luồng inventory hiện có để áp dụng các kiểm tra và quyền nghiệp vụ. [API phiếu nhập](../../inventory-service/src/main/java/com/bf/inventory/api/StockReceiptController.java) · [API đính kèm](../../inventory-service/src/main/java/com/bf/inventory/api/ReceiptAttachmentController.java)
- Kiểm thử đường đi từ tải ảnh đến xác nhận phiếu, bao gồm hóa đơn đọc thiếu dòng, mặt hàng chưa khớp, request gửi lại, phiếu bị sửa đồng thời và tệp đính kèm thuộc tenant khác.

**Điều kiện chuyển phase** — Nhân viên kho sửa được từng dòng, lưu đúng một phiếu nháp khi gửi lại request và xác nhận phiếu theo quy trình kho hiện tại.

Để thử lại khi kết nối bị gián đoạn, giữ trang mở và bấm nút gửi lại. Màn hình dùng lại nội dung và khóa của thao tác đang chờ. Nếu có người sửa phiếu trước khi xác nhận, tải phiên bản mới và rà soát lại các dòng. Khi chênh lệch giá cần phê duyệt, nhập ID, PIN của người có quyền phê duyệt và lý do để dùng quy trình phê duyệt hiện có của kho.

## Phase 3 — Pilot và mở rộng production

- Bật theo tenant cho một nhóm pilot. Theo dõi tỷ lệ trích xuất thành công, số trường phải sửa, tỷ lệ từ OCR đến phiếu nháp, p95 và chi phí mỗi hóa đơn. Không đưa ảnh, nội dung hóa đơn hoặc API key vào log. Chốt thời hạn lưu ảnh đính kèm và quy trình xóa trước pilot.
- Đặt hạn mức theo tenant. Chỉ retry có giới hạn với lỗi tạm thời. Duy trì luồng nhập tay nếu Gemini lỗi hoặc tính năng OCR bị tắt.
- Đối chiếu kết quả pilot với baseline và ngưỡng đã thống nhất. Chỉ mở rộng khi đạt tiêu chí về chất lượng, độ trễ, chi phí và phân quyền. Kiểm tra lại cách tắt OCR theo tenant trước mỗi đợt mở rộng.
