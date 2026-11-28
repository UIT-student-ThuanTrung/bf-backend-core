# Thư mục ảnh bill mẫu cho Giai đoạn 0 (PoC & Benchmark)

Đặt 10–30 ảnh hóa đơn thực tế (`.jpg`, `.jpeg`, `.png`) vào thư mục này để chạy benchmark với Gemini.

> Lưu ý: Không commit ảnh hóa đơn thật chứa thông tin khách hàng/NCC nhạy cảm lên git repo.

Nếu muốn tự động chấm điểm độ chính xác (`totalAmountAccuracyPercent`, `lineCountAccuracyPercent`), tạo thêm file cùng tên có đuôi `.expected.json` cạnh file ảnh (ví dụ `bill-01.jpg` -> `bill-01.expected.json`) theo mẫu [`sample-bill.expected.json.example`](sample-bill.expected.json.example).
