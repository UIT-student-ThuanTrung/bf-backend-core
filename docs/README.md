# 📚 bf-backend-core — Cổng Tài Liệu Kỹ Thuật (Documentation Portal)

Chào mừng bạn đến với tài liệu kỹ thuật của hệ thống microservices **Business Platform (`bf-backend-core`)**. Tài liệu này được thiết kế để giúp một lập trình viên mới hiểu rõ hệ thống từ bức tranh nghiệp vụ F&B tổng thể, mô hình kiến trúc, đến mã nguồn chi tiết và cách các microservice giao tiếp với nhau.

---

## 🗺️ Lộ Trình Đọc Tài Liệu Cho Developer Mới (Reading Roadmap)

Để nắm bắt hệ thống nhanh và hiệu quả nhất theo nguyên lý **Outside-In (từ vĩ mô đến vi mô)**, bạn nên đọc tài liệu theo thứ tự sau:

```mermaid
flowchart TD
    Step1["1. Tổng quan Kiến trúc\n(docs/01-architecture/overview.md)"] --> Step2["2. Mô hình Multi-tenancy\n(docs/01-architecture/multi-tenancy.md)"]
    Step2 --> Step3["3. API Gateway & Bảo vệ hệ thống\n(docs/01-architecture/api-gateway-and-resilience.md)"]
    Step3 --> Step4["4. Dịch vụ Định danh (auth-service)\n(docs/02-services/auth-service.md)"]
    Step4 --> Step5["5. Các Luồng Nghiệp Vụ Cốt Lõi\n(docs/03-business-flows/*)"]
    Step5 --> Step6["6. Kiểm thử Hợp đồng (Contract Testing)\n(docs/04-developer-guides/contract-testing-guide.md)"]
    Step6 --> Step7["7. Định hướng Phát triển Dịch vụ Mới\n(docs/02-services/roadmap-services.md)"]
```

---

## 📂 Danh Mục Tài Liệu Chi Tiết

### 1. Kiến Trúc Hệ Thống (Architecture)
- [**01-architecture/overview.md**](01-architecture/overview.md): Bức tranh toàn cảnh về nền tảng F&B SaaS, cấu trúc Mono-repo 10 services, sơ đồ kết nối mạng và phân chia dữ liệu.
- [**01-architecture/multi-tenancy.md**](01-architecture/multi-tenancy.md): Cơ chế cô lập dữ liệu đa khách thuê (Shared Database, Shared Schema với cột `tenant_id`), giải quyết bài toán chống lọt dữ liệu (Anti-Data Leakage).
- [**01-architecture/api-gateway-and-resilience.md**](01-architecture/api-gateway-and-resilience.md): Cổng truy cập tập trung, cơ chế gom Swagger UI, bộ lọc bảo mật đa tầng, và thuật toán Redis Token Bucket Rate Limiting có fallback đàn hồi.

### 2. Đặc Tả Dịch Vụ (Services)
- [**02-services/auth-service.md**](02-services/auth-service.md): Quản lý đăng ký tài khoản chủ quán, nhiều gian hàng (`owner_id`), xác định gian hàng (Tenant Resolution) và tạo nhân viên mã PIN 4 số.
- [**02-services/catalog-service.md**](02-services/catalog-service.md): Quản lý thực đơn / món ăn, vai trò Provider trong Spring Cloud Contract Testing.
- [**02-services/roadmap-services.md**](02-services/roadmap-services.md): Khảo sát và định hướng kiến trúc cho 7 microservice đang ở giai đoạn khung (`order-service`, `kitchen-service`, `inventory-service`, `table-service`, `cashflow-service`, `recipe-service`, `ai-service`).

### 3. Luồng Nghiệp Vụ Cốt Lõi (Business Flows)
- [**03-business-flows/tenant-onboarding-and-resolution.md**](03-business-flows/tenant-onboarding-and-resolution.md): Trình tự đăng ký 2 bước (Owner Account → Store) và xác thực gian hàng trên POS/KDS qua `tenantCode`.
- [**03-business-flows/staff-management-and-rbac.md**](03-business-flows/staff-management-and-rbac.md): Quy trình tạo tài khoản nhân viên thu ngân/bếp/kho với mã PIN và cơ chế chống trùng lặp theo từng tenant.

### 4. Sổ Tay Lập Trình Viên & Vận Hành (Guides)
- [**RUN_GUIDE.md**](RUN_GUIDE.md): Hướng dẫn khởi động hạ tầng phụ trợ (Docker Compose), cấu hình port và chạy ứng dụng cục bộ.
- [**04-developer-guides/contract-testing-guide.md**](04-developer-guides/contract-testing-guide.md): Hướng dẫn thực hành Consumer-Driven Contract Testing giữa API Gateway và các microservice nội bộ.

---

## 📌 Nguyên Tắc Cốt Lõi Khi Làm Việc Trên Codebase
Khi phát triển tính năng hoặc sửa lỗi, lập trình viên bắt buộc phải tuân thủ các quy tắc tại [`.agent/rules/`](../.agent/rules):
- **Không phá vỡ biên giới Tenant**: Mọi câu lệnh truy vấn dữ liệu phải có điều kiện `tenant_id`. Không bao giờ tin tưởng client-side ID mà không kiểm tra quyền sở hữu.
- **Root Cause First**: Không chỉnh sửa mã nguồn khi chưa hiểu rõ bản chất lỗi.
- **Contract Compatibility**: Không tự ý thay đổi breaking change trên các public API đã ký hợp đồng contract test.

