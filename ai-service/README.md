# AI Service · OCR hóa đơn nhập kho

PoC dùng Gemini để trích xuất thông tin nhà cung cấp, số hóa đơn và các dòng hàng từ ảnh. Service tiền xử lý ảnh và kiểm tra lại số lượng, đơn giá và tổng tiền trước khi trả kết quả.

## Chạy local

Đặt API key từ [Google AI Studio](https://aistudio.google.com/apikey) qua biến môi trường.

```powershell
$env:GEMINI_API_KEY = "<api-key>"
.\gradlew.bat :ai-service:bootRun
```

Bạn cũng có thể đặt `GEMINI_API_KEY` trong `ai-service/src/main/resources/application-local.yml`. File này được Git bỏ qua. Model mặc định là `gemini-2.5-flash` và có thể đổi bằng `GEMINI_OCR_MODEL`.

- `GET /api/v1/ai/poc/gemini/health` kiểm tra cấu hình và cho biết API key đã được đặt hay chưa.
- `POST /api/v1/ai/poc/bill-ocr` nhận ảnh qua form multipart với trường `file`. Mở Swagger UI tại `http://localhost:8090/swagger-ui.html` để thử.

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
