# AI Service · OCR hóa đơn nhập kho

Dịch vụ dùng Gemini để trích xuất thông tin nhà cung cấp, số hóa đơn và các dòng hàng từ ảnh. Service tiền xử lý ảnh và kiểm tra lại số lượng, đơn giá và tổng tiền trước khi trả kết quả.

## API Phase 1 qua gateway

Gửi `POST /api/v1/ai/bill-ocr` với Bearer JWT và ảnh JPEG hoặc PNG tối đa 10 MiB và 25 megapixel trong phần multipart `file`. API chỉ dành cho `OWNER` và `STOREKEEPER`. Gateway kiểm tra trạng thái phiên và chuyển tiếp JWT. AI service xác minh lại chữ ký JWT bằng JWKS của auth-service, kiểm tra danh tính gateway và lấy tenant từ claim `tenant_id`.

Chạy AI service trên cổng mặc định `8093` và inventory service trên `8089`. Đặt cùng giá trị bí mật `INTERNAL_GATEWAY_SECRET` cho gateway và AI service. Đặt `AI_SERVICE_URL` cho gateway nếu dùng địa chỉ khác `http://localhost:8093`, và `INVENTORY_SERVICE_URL=http://localhost:8089` khi chạy kho local. Nếu auth-service dùng địa chỉ khác, cấu hình `AUTH_SERVICE_JWKS_URL` cho cả hai service. AI service cần thêm `GEMINI_API_KEY`. Chỉ đưa cổng gateway ra mạng công khai.

```powershell
curl.exe -H "Authorization: Bearer $env:ACCESS_TOKEN" -F "file=@bill.jpg" http://localhost:8080/api/v1/ai/bill-ocr
```

Khi thành công, `data` chứa các trường đọc được, danh sách `lines` và `issues`. Dữ liệu thiếu giữ giá trị `null`. Đơn giá và thành tiền do server tính nằm riêng trong `inferredUnitPrice` và `inferredLineTotal`. `mathValid` phản ánh phép đối chiếu số học. Dùng `issues` để xác định trường người dùng cần bổ sung hoặc kiểm tra.

| HTTP | `errors.code` từ AI service | Trường hợp |
| --- | --- | --- |
| 400 | `INVALID_IMAGE` | Thiếu ảnh hoặc ảnh lỗi |
| 401 / 403 | | JWT không hợp lệ hoặc quyền truy cập bị từ chối |
| 403 | `TENANT_REQUIRED` | JWT thiếu tenant hợp lệ |
| 413 | `IMAGE_TOO_LARGE` | Ảnh vượt giới hạn |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | Request sai kiểu multipart |
| 429 | `OCR_RATE_LIMITED` | Gemini từ chối do hạn mức |
| 502 | `OCR_UPSTREAM_ERROR` | Gemini trả lỗi hoặc phản hồi sai cấu trúc |
| 503 | `OCR_UNAVAILABLE` | Gemini chưa được cấu hình hoặc không kết nối được |
| 504 | `OCR_TIMEOUT` | Hết thời gian chờ Gemini |

## Tích hợp project UI

Project UI gọi các API dưới đây qua gateway với JWT có tenant và chi nhánh hợp lệ. Nếu UI là web khác origin, đặt `GATEWAY_CORS_ALLOWED_ORIGINS` thành danh sách origin cách nhau bằng dấu phẩy. Gateway cho trình duyệt đọc `ETag` và `Location`.

| Bước | Hợp đồng API |
| --- | --- |
| Đọc ảnh | `POST /api/v1/ai/bill-ocr` với multipart `file`. Rà soát các trường thiếu và cảnh báo trước khi tạo phiếu. |
| Rà soát, ghép nguyên liệu | `GET /api/v1/suppliers` và `GET /api/v1/ingredients/lookup?q=...`. UI có thể tự điền khi khớp duy nhất theo tên hoặc mã và để người dùng chỉnh lại. Dùng `baseUnit`, `units[].unitName` và `units[].factorToBase` từ danh mục kho cho quy cách nhập. |
| Lưu ảnh | `POST /api/v1/inventory/attachments` với multipart `file`, tối đa 5 MiB. Dùng `data.invoiceImageUrl` trong phiếu nháp. Có thể bỏ ảnh khi nhập tay. |
| Tạo và sửa nháp | `POST /api/v1/stock-receipts` với `Idempotency-Key` là UUID. Khi mất phản hồi, gửi lại cùng khóa và payload. Khi sửa qua `PUT /api/v1/stock-receipts/{id}`, gửi `If-Match` chứa `ETag` mới nhất. Nếu trả `412`, tải và rà soát phiên bản mới. |
| Xác nhận | `GET /api/v1/stock-receipts/{id}/quote`, sau đó `POST /api/v1/stock-receipts/{id}/confirm` với `If-Match` và `confirmKey`. Gửi lại cùng `confirmKey` nếu mất phản hồi. Nếu quote yêu cầu phê duyệt, lấy `approvalId` từ quy trình `/api/v1/auth/receipt-approvals`. |
| Thống kê pilot tùy chọn | Sau khi lưu nháp từ OCR, gửi `POST /api/v1/ai/bill-ocr/review` với `reviewedFields` và `correctedFields`. Lỗi gửi thống kê không làm mất phiếu đã lưu. |

Tổng OCR là số đọc từ ảnh để rà soát. Tổng phiếu kho được tính từ số lượng và đơn giá trên các dòng đã xác nhận. Hợp đồng phiếu kho hiện không có trường giảm giá hoặc VAT tổng của hóa đơn.

## Pilot Phase 3

OCR qua gateway mặc định tắt. Để chạy pilot, bật profile `prod`, đặt `AI_OCR_ENABLED=true` và điền `AI_OCR_ALLOWED_TENANTS` bằng các UUID tenant pilot, phân cách bằng dấu phẩy.

- Đặt `AI_OCR_DAILY_TENANT_LIMIT` theo ngân sách pilot. Mặc định 100 lượt mỗi tenant mỗi ngày UTC. Tất cả replica dùng cùng `AI_OCR_REDIS_URL` để áp hạn mức nguyên tử. Mỗi yêu cầu vượt qua kiểm tra hạn mức tính một lượt, kể cả khi AI service hoặc Gemini trả lỗi.
- Tenant ngoài danh sách nhận `403 OCR_DISABLED`. Tenant hết hạn mức nhận `429 OCR_TENANT_LIMIT`. Redis không sẵn sàng thì OCR trả `503 OCR_QUOTA_UNAVAILABLE`. Project UI có thể chuyển sang nhập tay bằng các API phiếu kho.
- Để dừng toàn bộ, đặt `AI_OCR_ENABLED=false`. Để dừng một tenant, bỏ UUID khỏi danh sách. Triển khai lại cấu hình trên mọi replica rồi kiểm tra request OCR của tenant bị tắt trả `403`.

Ở môi trường QA riêng có thể đặt `AI_OCR_ENABLED=true`, `AI_OCR_ALLOW_ALL_TENANTS=true` và `AI_OCR_DAILY_TENANT_LIMIT=0`. Profile `prod` đặt chế độ danh sách tenant trong cấu hình ứng dụng.

| Log pilot | Cách đối chiếu |
| --- | --- |
| `event=bill_ocr` | Tính tỷ lệ HTTP 200 và p95 của `duration_ms` theo tenant trên các lượt đã qua kiểm tra hạn mức. |
| `event=bill_ocr_draft` | Chia số sự kiện lưu nháp từ màn hình cho số lượt OCR thành công để ước tính tỷ lệ đi đến nháp. Chia tổng `corrected_fields` cho tổng `reviewed_fields` để đo chỉnh sửa tên hàng, đơn vị, số lượng và đơn giá. Sự kiện có thể thiếu nếu trình duyệt ngắt kết nối sau khi kho lưu thành công. |
| `event=bill_ocr_usage` | Tổng hợp token đầu vào, đầu ra và token suy luận theo model. Dùng biểu giá áp dụng cho tài khoản Gemini để ước tính chi phí mỗi lượt OCR. |

Trước khi cấp quyền pilot, cần chốt thời hạn lưu ảnh đính kèm và quy trình xóa với đơn vị sở hữu dữ liệu kho. Lấy baseline và thống nhất ngưỡng chất lượng, p95 và ngân sách trước khi mở rộng danh sách tenant.

## Chạy PoC local

Đặt API key từ [Google AI Studio](https://aistudio.google.com/apikey) qua biến môi trường.

```powershell
$env:GEMINI_API_KEY = "<api-key>"
$env:SPRING_PROFILES_ACTIVE = "local"
$env:SERVER_ADDRESS = "127.0.0.1"
.\gradlew.bat :ai-service:bootRun
```

Bạn cũng có thể đặt `GEMINI_API_KEY` trong `ai-service/src/main/resources/application-local.yml`. File này được Git bỏ qua. Model mặc định là `gemini-2.5-flash` và có thể đổi bằng `GEMINI_OCR_MODEL`.

- `GET /api/v1/ai/poc/gemini/health` kiểm tra cấu hình và cho biết API key đã được đặt hay chưa.
- `POST /api/v1/ai/poc/bill-ocr` nhận ảnh qua form multipart với trường `file`. Mở Swagger UI tại `http://localhost:8093/swagger-ui.html` để thử.

## Benchmark

Đặt ảnh mẫu và các file `.expected.json` tương ứng trong [poc-samples](poc-samples/README.md), rồi gọi `POST /api/v1/ai/poc/benchmark` khi chạy service local.

```json
{
  "folderPath": "ai-service/poc-samples",
  "includeDetails": false,
  "reportOutputDir": "ai-service/build/ocr-reports"
}
```

Service xuất báo cáo JSON và Markdown vào thư mục chỉ định.

## Kiểm tra

```powershell
.\gradlew.bat checkConventions :ai-service:test
```
