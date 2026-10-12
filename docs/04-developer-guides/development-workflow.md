# 💻 Sổ Tay Quy Trình Phát Triển (Development Workflow)

## 1. Mục Tiêu

Tài liệu này hướng dẫn các quy chuẩn làm việc hàng ngày dành cho lập trình viên trên repository `bf-backend-core`: từ việc thiết lập môi trường, quy tắc phân nhánh Git, nguyên tắc viết code Java/Spring Boot đến kiểm thử và tạo Pull Request.

---

## 2. Thiết Lập Môi Trường Phát Triển Cục Bộ

1. **Khóa cứng JDK 21:**
   - Dự án sử dụng **Java 21 (LTS)** được cấu hình khóa cứng qua Gradle Toolchain.
   - Kiểm tra JDK trên máy:
     ```bash
     .\gradlew.bat javaToolchains
     ```
2. **Khởi động dịch vụ phụ trợ (Hạ tầng Docker):**
   - Chạy các container PostgreSQL, Redis, RabbitMQ và Adminer:
     ```bash
     docker compose -f infra/docker-compose.yml up -d
     ```
   - Chi tiết về port và tài khoản mặc định được nêu tại [`docs/RUN_GUIDE.md`](../RUN_GUIDE.md).

---

## 3. Quy Ước Phân Nhánh Git & Commit (Branching Strategy)

- **Nhánh chính (Trunk branches):**
  - `main`: Nhánh production ổn định.
  - `dev`: Nhánh tích hợp chính của toàn bộ nhóm phát triển. Mọi tính năng sau khi test xong đều được tạo PR vào nhánh này.
- **Nhánh tính năng (Feature branches):**
  - Đặt tên theo chuẩn: `feature/<module-or-ticket-name>` (Ví dụ: `feature/gateway-filters-and-redis-rate-limiting`, `feature/auth-service`).
- **Quy ước Commit Message:**
  - Áp dụng chuẩn Conventional Commits:
    - `feat(<module>): ...` (Thêm tính năng mới)
    - `fix(<module>): ...` (Sửa lỗi)
    - `refactor(<module>): ...` (Tái cấu trúc mã nguồn không đổi hành vi)
    - `test(<module>): ...` (Bổ sung hoặc sửa test)
    - `chore: ...` (Thay đổi build script, CI config)

---

## 4. Các Quy Chuẩn Lập Trình Bắt Buộc (Engineering Standards)

Khi viết mã nguồn Java và Spring Boot trong dự án, lập trình viên bắt buộc phải tuân theo các quy tắc tại [`.agent/rules/`](../../.agent/rules):

1. **Kiến trúc phân tầng rõ ràng (Layering):**
   - `Controller`: Chỉ ánh xạ HTTP, validate DTO đầu vào và map response. Không viết business logic tại Controller.
   - `Service`: Xử lý business rules, điều phối use-case và quản lý ranh giới `@Transactional`.
   - `Repository`: Chỉ thực hiện các thao tác persistence và query DB.
   - `DTO / Mapper`: Bắt buộc dùng explicit DTO và MapStruct để chuyển đổi giữa DTO và Entity. **Không bao giờ trả trực tiếp JPA Managed Entity ra ngoài API**.
2. **Dependency Injection:**
   - Ưu tiên Constructor Injection (hoặc dùng `@RequiredArgsConstructor` của Lombok). Không dùng Field Injection (`@Autowired` trên field).
3. **Bảo mật & Biến môi trường:**
   - Không bao giờ hardcode mật khẩu, token, secret keys vào mã nguồn hoặc file cấu hình. Luôn dùng cú pháp `${ENV_VAR:default_value}`.
   - Không in mật khẩu hoặc PIN vào logs (dùng logger ở mức thích hợp và redact thông tin nhạy cảm).
4. **Kiểm soát giao dịch (Transactions):**
   - Không mở database transaction dài khi đang thực hiện các network call ra dịch vụ bên ngoài (HTTP/REST client).

---

## 5. Quy Trình Kiểm Thử Trước Khi Tạo PR (Local Pre-PR Verification)

Trước khi commit và đẩy mã nguồn lên remote repository, lập trình viên bắt buộc phải chạy các bước kiểm tra sau tại máy cục bộ:

```bash
# 1. Chạy test cho service bạn vừa chỉnh sửa (Ví dụ: auth-service)
.\gradlew.bat :auth-service:test

# 2. Chạy toàn bộ test suite của mono-repo để đảm bảo không gây regression
.\gradlew.bat test

# 3. Kiểm tra tính toàn vẹn của build và đóng gói
.\gradlew.bat build -x test
```

Pipeline CI trên GitHub Actions ([`.github/workflows/ci.yml`](file:///d:/WorkSpace/Bussiness-Platform/bf-backend-core/.github/workflows/ci.yml)) sẽ tự động phát hiện các file thay đổi và chạy kiểm thử tự động tương ứng khi bạn tạo Pull Request.

