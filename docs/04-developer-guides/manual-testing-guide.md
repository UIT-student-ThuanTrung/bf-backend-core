# 🧪 Sổ Tay Kiểm Thử Thủ Công Đa Khách Thuê & Xác Thực (Manual Testing Guide)

Tài liệu này cung cấp kịch bản kiểm thử toàn diện từ đầu đến cuối (End-to-End) trên giao diện Swagger UI hoặc cURL nhằm xác minh 3 trụ cột kỹ thuật cốt lõi:
1. **Cô lập không gian tên (Namespace Isolation):** Nhân viên ở các quán khác nhau có thể trùng `username`.
2. **Xác thực nhân viên & Cấp phát JWT RSA-256:** Đăng nhập bằng mã PIN 4 số và nhận access token có chữ ký số bất đối xứng.
3. **Chống lọt dữ liệu chéo (Cross-tenant Data Isolation):** Cơ chế Hibernate `@Filter` tự động ép điều kiện `tenant_id` ở tầng ORM, ngăn chặn triệt để hành vi truy cập chéo.

---

## 🛠️ 1. Khởi Động Môi Trường Kiểm Thử

### Bước 1: Khởi động Hạ tầng Docker (PostgreSQL & Adminer)
Mở cửa sổ PowerShell hoặc Terminal:
```bash
docker compose -f infra/docker-compose.yml up -d
```
Container `bf-postgres` sẽ tạo sẵn database `auth_db` trên port `5432`.

### Bước 2: Khởi chạy `auth-service`
Mở cửa sổ Terminal thứ hai:
```bash
# Windows
.\gradlew.bat :auth-service:bootRun

# Linux / macOS
./gradlew :auth-service:bootRun
```
Chờ đến khi xuất hiện dòng `Started AuthServiceApplication in ... seconds` tại port `8083`.

*(Tùy chọn)* Nếu muốn kiểm thử qua Central Gateway:
```bash
.\gradlew.bat :api-gateway:bootRun
```
Truy cập qua Gateway tại cổng `8080`.

---

## 🌐 2. Địa Chỉ Truy Cập Giao Diện Kiểm Thử

- **Swagger UI (Trực tiếp Auth Service):** [http://localhost:8083/swagger-ui.html](http://localhost:8083/swagger-ui.html)
- **Swagger UI (Qua Central Gateway):** [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html) *(Chọn dropdown "Auth Service")*
- **Adminer (Quản trị Database qua Web):** [http://localhost:8085](http://localhost:8085)
  - Hệ thống: `PostgreSQL`
  - Máy chủ: `bf-postgres` (hoặc `localhost` nếu dùng client ngoài như DBeaver)
  - Tên người dùng / Mật khẩu: `postgres` / `secretpassword`
  - Cơ sở dữ liệu: `auth_db`

---

## 📋 3. Kịch Bản Kiểm Thử Từng Bước (Scenario Walkthrough)

Kịch bản mô phỏng 2 gian hàng cạnh tranh nhau:
- **Cửa hàng A:** Trà Sữa Tắc (`trasuatac`)
- **Cửa hàng B:** Phở Gia Truyền (`phogiastruyen`)

```mermaid
sequenceDiagram
    autonumber
    actor Tester as Developer / QA
    participant Swagger as Swagger UI / Client
    participant Auth as auth-service :8083
    participant DB as PostgreSQL (auth_db)

    Note over Tester, DB: 1. Khởi tạo 2 cửa hàng độc lập
    Tester ->> Swagger: Tạo Quán A (ownerIdA -> tenantIdA)
    Tester ->> Swagger: Tạo Quán B (ownerIdB -> tenantIdB)

    Note over Tester, DB: 2. Kiểm thử cô lập Namespace (Cùng username "thuong")
    Tester ->> Swagger: Tạo NV "thuong" tại Quán A (PIN 1234, X-Tenant-Id: tenantIdA)
    Swagger ->> Auth: POST /api/v1/auth/staffs
    Auth ->> DB: INSERT users (tenant_id = tenantIdA)
    Auth -->> Swagger: 201 Created

    Tester ->> Swagger: Tạo NV "thuong" tại Quán B (PIN 5678, X-Tenant-Id: tenantIdB)
    Swagger ->> Auth: POST /api/v1/auth/staffs
    Auth ->> DB: INSERT users (tenant_id = tenantIdB)
    Auth -->> Swagger: 201 Created (Thành công, không trùng lặp!)

    Note over Tester, DB: 3. Đăng nhập hợp lệ & Cấp Token
    Tester ->> Swagger: Login Quán A (thuong / 1234 / X-Tenant-Id: tenantIdA)
    Auth -->> Swagger: 200 OK + RS256 JWT Token

    Note over Tester, DB: 4. Kiểm thử Chặn Truy Cập Chéo
    Tester ->> Swagger: Login gửi thông tin Quán A nhưng Header Quán B (X-Tenant-Id: tenantIdB)
    Auth ->> DB: Query SELECT WHERE tenant_id = tenantIdB AND username = 'thuong'
    Auth -->> Swagger: 401 Unauthorized ("Invalid username or PIN")
```

---

### 🟢 Bước 1: Khởi tạo Gian Hàng A (Trà Sữa Tắc)

1. Mở nhóm **Tenant Registration** > Chọn `POST /api/v1/auth/registration/account` > Bấm **Try it out**.
2. Nhập request body:
   ```json
   {
     "email": "chuanquana@gmail.com",
     "phone": "0901111111",
     "fullName": "Chủ Quán A"
   }
   ```
3. Bấm **Execute**. Sao chép mã `userId` từ response (đây là `ownerIdA`).
4. Chọn `POST /api/v1/auth/registration/store` > Bấm **Try it out** > Nhập:
   ```json
   {
     "ownerId": "<Dán userId vừa sao chép>",
     "tenantCode": "trasuatac",
     "tenantName": "Trà Sữa Tắc",
     "password": "Password123"
   }
   ```
5. Bấm **Execute**. Sao chép mã `tenantId` trả về (đây là `tenantIdA`, ví dụ: `11111111-1111-1111-1111-111111111111`).

---

### 🟢 Bước 2: Khởi tạo Gian Hàng B (Phở Gia Truyền)

1. Chọn `POST /api/v1/auth/registration/account`:
   ```json
   {
     "email": "chuanquanb@gmail.com",
     "phone": "0902222222",
     "fullName": "Chủ Quán B"
   }
   ```
2. Bấm **Execute**, sao chép `userId` (`ownerIdB`).
3. Chọn `POST /api/v1/auth/registration/store`:
   ```json
   {
     "ownerId": "<Dán userId Quán B>",
     "tenantCode": "phogiastruyen",
     "tenantName": "Phở Gia Truyền",
     "password": "Password123"
   }
   ```
4. Bấm **Execute**, sao chép `tenantId` (`tenantIdB`, ví dụ: `22222222-2222-2222-2222-222222222222`).

---

### 🟢 Bước 3: Tạo Nhân Viên `thuong` Thuộc Gian Hàng A

1. Mở nhóm **Staff** > Chọn `POST /api/v1/auth/staffs` > Bấm **Try it out**.
2. Điền các tham số:
   - **`X-Tenant-Id` (Header):** Dán mã `tenantIdA`.
   - **Request body:**
     ```json
     {
       "username": "thuong",
       "pin": "1234",
       "fullName": "Nguyễn Thị Thương - Quán A",
       "role": "CASHIER"
     }
     ```
3. Bấm **Execute**:
   - **Kết quả:** `201 Created`.
   - **Cơ chế ngầm:** `TenantEntityListener` tự động gán `tenant_id = tenantIdA` vào database.

---

### 🟢 Bước 4: Kiểm Thử Cô Lập Namespace (Tạo Cùng Username `thuong` Cho Gian Hàng B)

Hai quán khác nhau có quyền có nhân viên cùng tên đăng nhập `thuong`:
1. Vẫn ở API `POST /api/v1/auth/staffs` > Bấm **Try it out**.
2. Điền các tham số:
   - **`X-Tenant-Id` (Header):** Dán mã `tenantIdB` (Quán B).
   - **Request body:**
     ```json
     {
       "username": "thuong",
       "pin": "5678",
       "fullName": "Trần Văn Thương - Quán B",
       "role": "CASHIER"
     }
     ```
3. Bấm **Execute**:
   - **Kết quả:** Trả về `201 Created` thành công!
   - Không hề xảy ra xung đột `DuplicateResourceException` vì Unique Constraint được scoped riêng theo `(tenant_id, LOWER(username))`.

---

### 🟢 Bước 5: Kiểm Thử Đăng Nhập & Cấp Token Đúng Gian Hàng

1. Mở API `POST /api/v1/auth/staffs/login` > Bấm **Try it out**.
2. Đăng nhập nhân viên Quán A:
   - **`X-Tenant-Id` (Header):** Dán `tenantIdA`.
   - **Request body:**
     ```json
     {
       "username": "thuong",
       "pin": "1234"
     }
     ```
3. Bấm **Execute**:
   - **Kết quả:** `200 OK`.
   - Trả về payload chứa `accessToken` RSA-256, `tokenType: "Bearer"`, `expiresIn: 28800`.
   - Giải mã token (ví dụ trên `jwt.io`), claim `tenant_id` mang giá trị `tenantIdA`, `role: "CASHIER"`.

---

### 🔴 Bước 6: Kiểm Thử Chặn Truy Cập Chéo (Cross-tenant Data Isolation)

Thực hiện hành vi tấn công giả định: Sử dụng thông tin đăng nhập của Quán A nhưng cố tình gửi Header `X-Tenant-Id` của Quán B:

1. Vẫn ở API `POST /api/v1/auth/staffs/login`:
   - **`X-Tenant-Id` (Header):** Nhập `tenantIdB` (Quán Phở).
   - **Request body:** Nhập username và PIN của Quán Trà Sữa:
     ```json
     {
       "username": "thuong",
       "pin": "1234"
     }
     ```
2. Bấm **Execute**:
   - **Kết quả:** Hệ thống trả về `401 Unauthorized` (`"Invalid username or PIN"`).
   - **Bản chất kỹ thuật:**
     - `TenantContextFilter` đọc `X-Tenant-Id` là Quán B và lưu vào `TenantContextHolder`.
     - `TenantFilterAspect` kích hoạt Hibernate Filter `WHERE tenant_id = tenantIdB`.
     - Câu lệnh SQL tự động ép điều kiện `tenant_id = tenantIdB`. Ở Quán B, mật khẩu PIN của `thuong` là `5678`, chứ không phải `1234` của Quán A. Việc xâm nhập chéo gian hàng hoàn toàn thất bại!

---

### 🔴 Bước 7: Kiểm Thử Header Sai Định Dạng (Validation)

1. Ở API `POST /api/v1/auth/staffs/login`:
   - **`X-Tenant-Id` (Header):** Nhập chuỗi không hợp lệ: `invalid-uuid-string`.
   - **Request body:** `{"username": "thuong", "pin": "1234"}`
2. Bấm **Execute**:
   - **Kết quả:** Trả về ngay `400 Bad Request` kèm thông báo: `"Invalid X-Tenant-Id format. Must be a valid UUID."`.

---

## 🔍 4. Quan Sát Câu Lệnh SQL & Log Thực Tế

Trong lúc thực thi các request trên, hãy quan sát console của Terminal đang chạy `auth-service`:

```sql
Hibernate: 
    select
        u1_0.id,
        u1_0.full_name,
        u1_0.password_hash,
        u1_0.role_code,
        u1_0.status,
        u1_0.tenant_id,
        u1_0.username 
    from
        users u1_0 
    where
        u1_0.tenant_id=?   <--- HIBERNATE ĐÃ TỰ ĐỘNG CHÈN ĐIỀU KIỆN LỌC TENANT
        and lower(u1_0.username)=lower(?)
```

Kèm log kích hoạt từ AOP Aspect:
```text
DEBUG ... c.b.a.m.TenantFilterAspect : Enabled Hibernate filter 'tenantFilter' with tenantId: 11111111-...
```

Sau khi kết thúc request, khối `finally` trong `TenantContextFilter` gọi `TenantContextHolder.clear()`, bảo đảm thread pool hoàn toàn sạch context cho request tiếp theo.

