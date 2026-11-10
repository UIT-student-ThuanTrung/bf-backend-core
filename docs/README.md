# 📚 bf-backend-core — Cổng Tài Liệu Kỹ Thuật (Documentation Portal)

Chào mừng bạn đến với cổng tài liệu kỹ thuật của hệ thống microservices **Business Platform (`bf-backend-core`)**. Tài liệu này dành cho các lập trình viên backend, DevOps và QA để phát triển, cấu hình, kiểm thử và vận hành các microservices.

---

## 🏛️ Tài Liệu Nghiệp Vụ & Kiến Trúc Chung Được Quản Lý Tại `bf-product-docs`

> [!IMPORTANT]
> Toàn bộ nguồn sự thật về yêu cầu nghiệp vụ (User Stories, Use Cases), quyết định kiến trúc chính thức (ADR), hợp đồng API (OpenAPI Contract) và thiết kế giao diện được quản lý tập trung tại kho tài liệu:
>
> 📁 **[`bf-product-docs`](../../bf-product-docs/)**

Các tài liệu cấp sản phẩm, kiến trúc hệ thống và luồng nghiệp vụ as-built đã được chuyển giao hoàn toàn sang `bf-product-docs`:

| Chủ đề | Tài liệu tại `bf-product-docs` | Trạng thái |
|---|---|---|
| **Tổng quan kiến trúc** | [`architecture/overview.md`](../../bf-product-docs/architecture/overview.md) | As-Built |
| **Mô hình Multi-Tenancy** | [`architecture/multi-tenancy.md`](../../bf-product-docs/architecture/multi-tenancy.md) | As-Built |
| **Lộ trình dịch vụ** | [`planning/service-roadmap.md`](../../bf-product-docs/planning/service-roadmap.md) | Proposed |
| **Luồng công thức & trừ kho BOM** | [`analysis/as-built/recipe-bom-deduction.md`](../../bf-product-docs/analysis/as-built/recipe-bom-deduction.md) | As-Built |
| **Luồng nhân viên & RBAC** | [`analysis/as-built/staff-rbac.md`](../../bf-product-docs/analysis/as-built/staff-rbac.md) | As-Built |
| **Luồng đăng ký gian hàng** | [`analysis/as-built/tenant-onboarding.md`](../../bf-product-docs/analysis/as-built/tenant-onboarding.md) | As-Built |
| **Báo cáo tiến độ baseline** | [`reports/2026-10-29-project-status.md`](../../bf-product-docs/reports/2026-10-29-project-status.md) | Report |

---

## 📂 Danh Mục Tài Liệu Kỹ Thuật Backend

### 1. Kiến Trúc Kỹ Thuật Backend
- [**01-architecture/api-gateway-and-resilience.md**](01-architecture/api-gateway-and-resilience.md): Cổng truy cập tập trung, cơ chế gom Swagger UI, bộ lọc bảo mật đa tầng, ma trận định tuyến động và thuật toán Redis Token Bucket Rate Limiting.

### 2. Thiết Kế Dịch Vụ & Thư Viện Cục Bộ (Services & Libraries)
- [**02-services/auth-service.md**](02-services/auth-service.md): Thiết kế dịch vụ định danh, lược đồ CSDL `auth_db`, vòng đời RSA token, mã hóa PIN và phân quyền nội bộ. *(Đặc tả API tham chiếu `bf-product-docs/contracts/openapi/`)*.
- [**02-services/catalog-service.md**](02-services/catalog-service.md): Quản lý thực đơn, vai trò Provider trong Spring Cloud Contract Testing. *(Đặc tả API tham chiếu `bf-product-docs/contracts/openapi/`)*.
- [**02-services/recipe-service.md**](02-services/recipe-service.md): Quản lý công thức định lượng (BOM), động cơ quy đổi đơn vị tính `DefaultUnitConversionEngine`, mô hình cập nhật 2 pha nguyên tử. *(Đặc tả API tham chiếu `bf-product-docs/contracts/openapi/`)*.

### 3. Sổ Tay Lập Trình Viên, Vận Hành & Kiểm Thử
- [**RUN_GUIDE.md**](RUN_GUIDE.md): Hướng dẫn khởi động hạ tầng phụ trợ (Docker Compose), cấu hình port, chạy trực tiếp các service và kiểm tra API.
- [**Test.md**](Test.md): **Sổ tay kiểm thử toàn diện hệ thống (End-to-End Test Suite & Manual)** — Hướng dẫn từ A-Z khởi chạy hạ tầng backend, hệ sinh thái công cụ test (Swagger, Adminer, Redis, cURL), kịch bản test chi tiết và bộ test tự động Gradle.
- [**04-developer-guides/manual-testing-guide.md**](04-developer-guides/manual-testing-guide.md): Kịch bản kiểm thử toàn diện End-to-End trên Swagger UI và cURL.
- [**04-developer-guides/contract-testing-guide.md**](04-developer-guides/contract-testing-guide.md): Hướng dẫn thực hành Consumer-Driven Contract Testing giữa API Gateway, Recipe Service và Provider Catalog Service.
- [**04-developer-guides/development-workflow.md**](04-developer-guides/development-workflow.md): Quy chuẩn phân nhánh Git, Conventional Commits, nguyên tắc kiến trúc và kiểm tra trước khi tạo Pull Request.
- [**04-developer-guides/ci-cd-pipeline.md**](04-developer-guides/ci-cd-pipeline.md): Kiến trúc pipeline CI/CD GitHub Actions: rà quét secret, kiểm thử ma trận song song, đóng gói stubs và xác thực build.

### 4. Kiến Trúc & Chi Tiết Bảo Mật (Security)
- [**security/README.md**](security/README.md): Tổng quan mô hình phòng thủ đa tầng (Defense in Depth) và mục lục 12 tệp phân tích bảo mật chi tiết (`01_GATEWAY_JWT...` đến `12_INTERNAL_GATEWAY_SECRET.md`).
- **Lịch sử khắc phục lỗ hổng an ninh:** Đã lưu trữ tại [`docs/archive/security/`](archive/security/).

---

## 📌 Nguyên Tắc Cốt Lõi Khi Làm Việc Trên Codebase
Khi phát triển tính năng hoặc sửa lỗi, lập trình viên bắt buộc phải tuân theo các quy tắc tại [`.agent/rules/`](../.agent/rules):
- **Không phá vỡ biên giới Tenant**: Mọi câu lệnh truy vấn dữ liệu phải có điều kiện `tenant_id`. Không bao giờ tin tưởng client-side ID mà không kiểm tra quyền sở hữu.
- **Root Cause First**: Không chỉnh sửa mã nguồn khi chưa hiểu rõ bản chất lỗi.
- **Contract Compatibility**: Không tự ý thay đổi breaking change trên các public API đã ký hợp đồng contract test.
