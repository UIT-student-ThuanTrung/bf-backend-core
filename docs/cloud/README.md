# Cloud QA tạm dừng

Nhánh feature/cloud-integration dành cho một người nghiên cứu sau đồ án. Không bật trên dev, không dùng dữ liệu nhóm. Một bộ Backend Java 21 / Spring Boot 4 chạy trên Windows, HTTPS loopback, DB theo service. Cùng nghiệp vụ cho các môi trường.

| Lựa chọn | PostgreSQL | Redis | Ảnh |
|---|---|---|---|
| Local mặc định | Docker | Docker | Theo cấu hình nhánh hiện hành |
| neon-qa | Direct | Docker QA riêng | R2 nếu cung cấp đủ biến |
| cloud-demo | Direct | Upstash TLS | R2 |

Clone đầy đủ lịch sử, checkout nhánh này. Local theo README gốc và gói cấu hình Local của nhóm. Hai chế độ còn lại chọn tường minh bằng infra/cloud/cloud.ps1, dùng profile Spring local cho trust nội bộ và lớp cấu hình ngoài riêng. Không chỉ thêm tên profile vào IntelliJ. Tất cả JVM phải dùng cùng một mode.

[Xem cách chuẩn bị và chạy](SETUP.md) · [Kết quả](CLOUD-STATUS.md) · [Rủi ro](KNOWN-ISSUES.md) · [Tiếp tục](RESUME-CLOUD.md).
