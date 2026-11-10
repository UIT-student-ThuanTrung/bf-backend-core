# 📋 Kế Hoạch Triển Khai Kỹ Thuật Chi Tiết: US-21 & TECH-07
# Khóa/Mở Khóa Nhân Viên, Đặt Lại PIN, Tự Đổi PIN & Thu Hồi Token Đa Tầng

> **User Story:** US-21 - Khóa/mở khóa nhân viên, đặt lại PIN và để nhân viên tự đổi PIN  
> **Technical Tasks liên quan:**  
> - `#150 TECH-07: API Gateway Security & Real-Time Tenant Blacklist Check`  
> - `US-04: Đăng nhập PIN & Chống Brute-force (Sai 5 lần khóa tạm 5 phút)`  
> - `US-60: Nhật ký hoạt động bất biến (Audit Logs cho thao tác bảo mật)`  
> **Epic:** `EP01 - Tenant, Tài khoản & Xác thực`  
> **Mức độ ưu tiên:** `P1 - MVP` (Bắt buộc)  
> **Actors:** Chủ gian hàng (`OWNER`), Quản lý (`MANAGER`), Nhân viên (`STAFF`: `CASHIER`, `WAITER`, `KITCHEN`, `STOREKEEPER`)  
> **Nền tảng mục tiêu:** `Web Admin` & `POS Desktop / Tablet`  
> **Phạm vi dịch vụ:** `auth-service`, `api-gateway`, `common-library`

---

## 🎯 1. Bối Cảnh Nghiệp Vụ & Mục Tiêu Kỹ Thuật (Business Context & Goals)

### 1.1. Bối cảnh thực tế tại nhà hàng / quán F&B
Trong môi trường kinh doanh dịch vụ ăn uống (F&B) đa chi nhánh:
1. **Rủi ro nhân sự nghỉ việc đột xuất hoặc có hành vi gian lận:** Nhân viên thu ngân, phục vụ, kho có thể nghỉ việc giữa chừng hoặc bị phát hiện có hành vi gian lận (thụt két, sửa giá, hủy món bất thường). Chủ gian hàng (`OWNER`) hoặc Quản lý chi nhánh (`MANAGER`) cần quyền khóa tài khoản nhân viên ngay lập tức. Toàn bộ các phiên làm việc đang mở trên máy POS, tablet, web phải bị **ngắt kết nối tức thì (Real-time Session Revocation)** dưới 150ms mà không được phép chờ đến khi JWT hết hạn (thường kéo dài 8–12 tiếng ca trực).
2. **Quên hoặc lộ mã PIN trên thiết bị dùng chung:** Thiết bị POS tại quầy thu ngân hoặc tablet order tại bàn thường là thiết bị dùng chung giữa nhiều nhân viên. Mã PIN dễ bị đồng nghiệp nhìn thấy hoặc nhân viên quên mã PIN sau thời gian nghỉ phép. Quản lý cần khả năng cấp lại mã PIN tạm thời, và hệ thống phải ép buộc nhân viên tự đổi PIN mới ngay tại lần đăng nhập kế tiếp.
3. **Nguy cơ tấn công dò mã PIN (Brute-force PIN):** Để thuận tiện thao tác nhanh trên màn hình cảm ứng POS, mã PIN thường ngắn (4 đến 6 chữ số). Kẻ xấu hoặc nhân viên khác có thể thử nhập nhiều lần để truy cập trái phép vào tài khoản của người khác. Hệ thống bắt buộc phải có cơ chế tự động khóa tài khoản tạm thời 5 phút sau 5 lần nhập sai liên tiếp.
4. **Bảo toàn tính toàn vẹn dữ liệu (Data Integrity):** Việc khóa tài khoản nhân viên chỉ tước quyền đăng nhập và vô hiệu hóa các phiên làm việc hiện hành. Toàn bộ lịch sử ca làm việc (`shifts`), lịch sử đơn hàng (`orders`), hóa đơn và phiếu thu chi trước đó của nhân viên vẫn phải được bảo toàn nguyên vẹn để phục vụ đối soát kế toán.
5. **Bảo vệ Chủ sở hữu duy nhất (Sole Owner Protection):** Hệ thống không được phép cho phép khóa tài khoản `OWNER` duy nhất của một gian hàng, ngăn ngừa tình huống gian hàng rơi vào trạng thái "mồ côi" không thể quản trị.
6. **Kiểm tra Blacklist đa tầng tại vành đai API Gateway (TECH-07):** API Gateway là chốt chặn đầu tiên, phải kiểm tra danh sách đen ở cả 3 cấp độ:
   - Cấp độ Token đơn lẻ: `blacklist:token:<jti>` (Đăng xuất lẻ)
   - Cấp độ Nhân viên: `blacklist:user:<userId>` (Nhân viên bị khóa hoặc reset bảo mật)
   - Cấp độ Toàn bộ Gian hàng: `blacklist:tenant:<tenantId>` (Gian hàng bị tạm ngừng/khóa dịch vụ)

---

## 📐 2. Tiêu Chí Nghiệm Thu Chi Tiết (Acceptance Criteria - AC)

```mermaid
flowchart TD
    US["US-21: Khóa/Mở Khóa Nhân Viên, Reset PIN & Bảo Mật"] --> AC1["AC-01: Khóa nhân viên & Thu hồi Token tức thì"]
    US --> AC2["AC-02: Mở khóa nhân viên & Hủy Blacklist"]
    US --> AC3["AC-03: Reset PIN & Cấp PIN tạm (must_change_pin=true)"]
    US --> AC4["AC-04: Nhân viên tự đổi PIN (Self Change PIN)"]
    US --> AC5["AC-05: Chống Brute-force: Sai 5 lần -> Khóa 5 phút"]
    US --> AC6["AC-06: Bảo vệ Sole Owner (Cấm khóa Owner duy nhất)"]
    US --> AC7["AC-07: Gateway Real-time Multi-level Blacklist Check"]
    US --> AC8["AC-08: Ghi nhật ký kiểm toán bất biến (Audit Log)"]
    US --> AC9["AC-09: Bảo toàn lịch sử dữ liệu & Phân quyền thao tác"]
```

### Chi tiết Given / When / Then:

* **AC-01: Khóa tài khoản nhân viên & Thu hồi phiên tức thì (Lock Staff & Real-time Revocation)**
  * **Given:** Người dùng đăng nhập Web Admin với vai trò `OWNER` hoặc `MANAGER` cùng `tenant_id` của nhân viên mục tiêu.
  * **When:** Gửi request `PATCH /api/v1/auth/staffs/{id}/lock` kèm lý do khóa.
  * **Then:**
    1. Cập nhật `users.status = 'LOCKED'`.
    2. Đẩy key `blacklist:user:<userId>` vào Redis với TTL bằng thời hạn hiệu lực tối đa của JWT token (mặc định 24h, giá trị: `"LOCKED"`).
    3. Cập nhật toàn bộ các bản ghi phiên đang active trong bảng `user_sessions` của nhân viên đó: `revoked_at = NOW()`, `revoked_reason = 'STAFF_LOCKED'`.
    4. Đồng thời thu hồi danh sách `jti` của các phiên đó vào Redis `blacklist:token:<jti>`.
    5. Ghi bản ghi vào bảng `audit_logs` với action `STAFF_LOCKED`.
    6. Ngay ở request tiếp theo từ máy POS/Web sử dụng token của nhân viên này, API Gateway lập tức từ chối với mã lỗi `401 Unauthorized` hoặc `403 Forbidden` (< 150ms).

* **AC-02: Mở khóa tài khoản nhân viên & Hủy Blacklist (Unlock Staff)**
  * **Given:** Nhân viên đang ở trạng thái `LOCKED` hoặc bị khóa tạm thời do nhập sai PIN.
  * **When:** `OWNER` hoặc `MANAGER` gửi request `PATCH /api/v1/auth/staffs/{id}/unlock`.
  * **Then:**
    1. Cập nhật `users.status = 'ACTIVE'`, reset `failed_attempts = 0`, xóa `locked_until = NULL`.
    2. Xóa key `blacklist:user:<userId>` khỏi Redis.
    3. Ghi bản ghi vào `audit_logs` với action `STAFF_UNLOCKED`.
    4. Trả về thông báo thành công. Nhân viên có thể tiến hành đăng nhập lại bình thường bằng mã PIN hiện tại của họ.

* **AC-03: Quản lý đặt lại mã PIN & Cấp PIN tạm thời (Manager Reset PIN)**
  * **Given:** Nhân viên quên mã PIN hoặc bị lộ PIN, cần cấp lại.
  * **When:** `OWNER` hoặc `MANAGER` gửi request `POST /api/v1/auth/staffs/{id}/reset-pin`.
  * **Then:**
    1. Hệ thống tự động sinh ngẫu nhiên mã PIN an toàn 4 hoặc 6 chữ số bằng CSPRNG (`SecureRandom`).
    2. Mã hóa mã PIN tạm bằng BCrypt và cập nhật vào `users.password_hash`.
    3. Thiết lập cờ `must_change_pin = TRUE`.
    4. Reset `failed_attempts = 0`, xóa `locked_until = NULL`.
    5. Thu hồi toàn bộ các phiên làm việc cũ đang mở của nhân viên trong bảng `user_sessions` và đẩy các `jti` cũ vào Redis `blacklist:token:<jti>`. (Không kích hoạt `blacklist:user` vĩnh viễn để nhân viên có thể đăng nhập ngay với PIN tạm).
    6. Ghi bản ghi vào `audit_logs` với action `PIN_RESET`.
    7. Trả về mã PIN tạm thời trong payload response để Quản lý bàn giao trực tiếp cho nhân viên.

* **AC-04: Nhân viên tự đổi mã PIN (Self Change PIN)**
  * **Given:** Nhân viên đã đăng nhập vào hệ thống (hoặc vừa đăng nhập bằng mã PIN tạm).
  * **When:** Nhân viên gửi request `POST /api/v1/auth/staffs/change-pin` với payload: `oldPin`, `newPin`, `confirmNewPin`.
  * **Then:**
    1. Kiểm tra `oldPin` khớp với mật mã hiện tại (`passwordEncoder.matches`). Nếu không khớp, trả về `400 Bad Request` ("Mã PIN cũ không chính xác").
    2. Kiểm tra `newPin.equals(confirmNewPin)`. Nếu không khớp, trả về `400 Bad Request` ("Mã PIN mới và xác nhận mã PIN không trùng khớp").
    3. Kiểm tra `!newPin.equals(oldPin)`. Nếu trùng, trả về `400 Bad Request` ("Mã PIN mới không được trùng với mã PIN hiện tại").
    4. Kiểm tra độ phức tạp của PIN (4–6 chữ số định dạng `^[0-9]{4,6}$`, không chấp nhận chuỗi quá đơn giản nếu bật chính sách).
    5. Cập nhật `password_hash = BCrypt(newPin)`, đặt `must_change_pin = FALSE`, cập nhật `pin_changed_at = NOW()`.
    6. Ghi bản ghi vào `audit_logs` với action `PIN_CHANGED`.
    7. Trả về thông báo thành công.

* **AC-05: Phòng chống Brute-force mã PIN tại POS (Brute-force PIN Protection)**
  * **Given:** Màn hình đăng nhập ca trực Web POS (`POST /api/v1/auth/staffs/login`).
  * **When - Case 1 (Tài khoản đang bị khóa tạm):**
    * Nếu tài khoản có `locked_until != null` và `locked_until > NOW()`:
    * Hệ thống lập tức từ chối đăng nhập với thông báo: *"Tài khoản tạm thời bị khóa do nhập sai nhiều lần. Vui lòng thử lại sau X phút hoặc liên hệ Quản lý để mở khóa sớm."*
  * **When - Case 2 (Nhập sai mã PIN):**
    * Tăng `failed_attempts += 1`.
    * Nếu `failed_attempts >= 5`: Thiết lập `locked_until = NOW() + 5 phút`.
    * Cập nhật vào DB và trả về mã lỗi `401 Unauthorized` kèm thông báo chung bảo mật: *"Tên đăng nhập hoặc mã PIN không chính xác."* (Không tiết lộ tài khoản có tồn tại hay không).
  * **When - Case 3 (Nhập đúng mã PIN):**
    * Reset `failed_attempts = 0`, xóa `locked_until = NULL`.
    * Trả về JWT token kèm cờ `mustChangePin`. Nếu `mustChangePin == true`, giao diện POS lập tức hiển thị Modal/Popup bắt buộc đổi mã PIN trước khi vào ca làm việc.

* **AC-06: Bảo vệ Sole Owner (Không thể khóa Chủ cửa hàng duy nhất)**
  * **Given:** Tài khoản mục tiêu có vai trò `OWNER`.
  * **When:** Có yêu cầu khóa tài khoản qua API `lock`.
  * **Then:** Hệ thống kiểm tra số lượng tài khoản `OWNER` có trạng thái `ACTIVE` trong cùng `tenant_id`. Nếu tài khoản mục tiêu là `OWNER` duy nhất đang hoạt động, hệ thống từ chối thực hiện và trả về lỗi `400 Bad Request` ("Không thể khóa tài khoản Chủ cửa hàng duy nhất của gian hàng").

* **AC-07: Gateway Real-time Multi-level Blacklist Check (TECH-07)**
  * **Given:** Request từ Client gửi lên API Gateway có mang Bearer JWT.
  * **When:** Request đi qua `JwtAuthGlobalFilter`.
  * **Then:** Gateway giải mã JWT, lấy `jti`, `userId` (claim sub), và `tenantId`. Gateway kiểm tra đồng thời 3 key trên Redis:
    1. `blacklist:token:<jti>`
    2. `blacklist:user:<userId>`
    3. `blacklist:tenant:<tenantId>`
  * Nếu bất kỳ key nào tồn tại, Gateway lập tức hủy request với `401 Unauthorized` / `403 Forbidden` ("Phiên làm việc đã bị thu hồi hoặc tài khoản/gian hàng đang bị khóa").
  * Toàn bộ thao tác kiểm tra thực hiện dưới dạng Non-blocking Reactive với Redis `ReactiveStringRedisTemplate`, thời gian phản hồi < 1ms.

* **AC-08: Ghi nhật ký kiểm toán bất biến (Immutable Audit Trail - US-60)**
  * Mọi hành vi: `STAFF_LOCKED`, `STAFF_UNLOCKED`, `PIN_RESET`, `PIN_CHANGED` đều phải được ghi lại trong bảng `audit_logs`.
  * Dữ liệu ghi nhận gồm: `tenant_id`, `user_id` (người thực hiện), `entity_name = 'User'`, `entity_id` (nhân viên mục tiêu), `action`, `details` (dưới dạng JSONB lưu lý do, địa chỉ IP, User-Agent, thời điểm).
  * Bản ghi Audit Log mang tính bất biến (Append-only), không cung cấp API chỉnh sửa hay xóa.

* **AC-09: Bảo toàn dữ liệu & Phân quyền chặt chẽ**
  * Nhân viên bị khóa tài khoản vẫn giữ nguyên toàn bộ lịch sử đơn hàng, ca trực, biên bản đối soát đã tạo trước đó.
  * Phân quyền:
    - Thao tác `lock`, `unlock`, `reset-pin`: Chỉ cho phép `OWNER` hoặc `MANAGER` cùng tenant (`@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")`).
    - Thao tác `change-pin`: Cho phép bất kỳ user đã xác thực (`@PreAuthorize("isAuthenticated()")`).

---

## 🔄 3. Sơ Đồ Luồng Hoạt Động Kỹ Thuật (Sequence Diagrams)

### Luồng 1: Khóa Nhân Viên & Gateway Chặn Đứng Phiên Tức Thì

```mermaid
sequenceDiagram
    autonumber
    actor Mgr as 👨‍💼 Quản Lý / Chủ Quán
    actor Staff as 🧑‍🍳 Nhân Viên (Đang mở POS)
    participant GW as 🚪 API Gateway
    participant Auth as 🔑 Auth-Service
    participant Redis as ⚡ Redis Blacklist
    participant DB as 🗄️ PostgreSQL (Auth DB)
    participant Downstream as 📦 Order / Catalog Service

    Mgr->>GW: PATCH /api/v1/auth/staffs/{staffId}/lock (Bearer Owner Token)
    GW->>Auth: Forward request (đã xác thực Header X-Internal-Secret)
    Auth->>DB: Kiểm tra quyền & kiểm tra Sole Owner
    Auth->>DB: UPDATE users SET status = 'LOCKED' WHERE id = staffId
    Auth->>DB: UPDATE user_sessions SET revoked_at = NOW(), revoked_reason = 'STAFF_LOCKED' WHERE user_id = staffId
    Auth->>Redis: SETEX blacklist:user:{staffId} 86400 "LOCKED"
    Auth->>DB: INSERT INTO audit_logs (action = 'STAFF_LOCKED', entity_id = staffId)
    Auth-->>Mgr: HTTP 200 OK ("Staff account locked and sessions revoked successfully")

    note over Staff, Downstream: Ngay lập tức, Nhân viên bấm tạo đơn trên POS
    Staff->>GW: POST /api/v1/orders (Bearer Staff Token cũ)
    GW->>Redis: Kiểm tra blacklist:user:{staffId}
    Redis-->>GW: Key Exists! ("LOCKED")
    GW-->>Staff: HTTP 401 Unauthorized ("Access denied: session revoked or account locked")
    note over GW: Request bị chặn đứng tại vành đai Gateway, bảo vệ an toàn cho nhà hàng!
```

---

### Luồng 2: Quản Lý Đặt Lại PIN & Ép Đổi PIN Lần Đầu Đăng Nhập

```mermaid
sequenceDiagram
    autonumber
    actor Mgr as 👨‍💼 Quản Lý
    actor Staff as 🧑‍🍳 Nhân Viên
    participant GW as 🚪 API Gateway
    participant Auth as 🔑 Auth-Service
    participant Redis as ⚡ Redis
    participant DB as 🗄️ PostgreSQL

    Mgr->>GW: POST /api/v1/auth/staffs/{staffId}/reset-pin
    GW->>Auth: Forward
    Auth->>Auth: Sinh PIN ngẫu nhiên CSPRNG (VD: "8391")
    Auth->>DB: UPDATE users SET password_hash = BCrypt("8391"), must_change_pin = TRUE
    Auth->>DB: Lấy các active jti trong user_sessions & đánh dấu revoked
    Auth->>Redis: Blacklist các active jti cũ
    Auth->>DB: INSERT INTO audit_logs (action = 'PIN_RESET')
    Auth-->>Mgr: HTTP 200 OK (temporaryPin: "8391", mustChangePin: true)

    note over Mgr, Staff: Quản lý bàn giao PIN tạm "8391" cho nhân viên
    Staff->>GW: POST /api/v1/auth/staffs/login (username, pin: "8391")
    GW->>Auth: Forward
    Auth->>DB: Xác thực PIN khớp, must_change_pin == true
    Auth->>DB: Ghi nhận bản ghi user_sessions mới
    Auth-->>Staff: HTTP 200 OK (accessToken, mustChangePin: true)

    note over Staff: Giao diện POS nhận mustChangePin = true -> Mở Modal ép đổi PIN
    Staff->>GW: POST /api/v1/auth/staffs/change-pin (oldPin: "8391", newPin: "6249", confirmNewPin: "6249")
    GW->>Auth: Forward
    Auth->>DB: Xác thực oldPin, cập nhật BCrypt("6249"), must_change_pin = FALSE, pin_changed_at = NOW()
    Auth->>DB: INSERT INTO audit_logs (action = 'PIN_CHANGED')
    Auth-->>Staff: HTTP 200 OK ("PIN changed successfully")
    note over Staff: Nhân viên vào ca bán hàng bình thường với mã PIN mới an toàn!
```

---

### Luồng 3: Chống Brute-force Đăng Nhập PIN POS

```mermaid
sequenceDiagram
    autonumber
    actor Attacker as 👤 Kẻ Xấu / Thao Tác Nhầm
    participant GW as 🚪 API Gateway
    participant Auth as 🔑 Auth-Service
    participant DB as 🗄️ PostgreSQL

    loop Thử PIN sai từ lần 1 đến lần 4
        Attacker->>GW: POST /api/v1/auth/staffs/login (pin sai)
        GW->>Auth: Forward
        Auth->>DB: UPDATE users SET failed_attempts = failed_attempts + 1
        Auth-->>Attacker: HTTP 401 Unauthorized ("Tên đăng nhập hoặc mã PIN không chính xác")
    end

    note over Attacker, Auth: Lần nhập sai thứ 5
    Attacker->>GW: POST /api/v1/auth/staffs/login (pin sai lần 5)
    GW->>Auth: Forward
    Auth->>DB: failed_attempts >= 5 -> UPDATE users SET locked_until = NOW() + 5 phút
    Auth-->>Attacker: HTTP 401 Unauthorized ("Tên đăng nhập hoặc mã PIN không chính xác")

    note over Attacker, Auth: Lần thử thứ 6 ngay sau đó
    Attacker->>GW: POST /api/v1/auth/staffs/login
    GW->>Auth: Forward
    Auth->>DB: SELECT locked_until FROM users -> locked_until > NOW()
    Auth-->>Attacker: HTTP 403 Forbidden ("Tài khoản đang bị tạm khóa. Vui lòng thử lại sau 5 phút hoặc nhờ Quản lý mở khóa")
```

---

## 🗄️ 4. Thiết Kế Cơ Sở Dữ Liệu Chi Tiết (Flyway V7 Migration)

Tạo file migration: [`auth-service/src/main/resources/db/migration/V7__add_staff_security_and_sessions.sql`](file:///d:/bf-backend-core/auth-service/src/main/resources/db/migration/V7__add_staff_security_and_sessions.sql)

```sql
-- ====================================================================
-- Migration: V7__add_staff_security_and_sessions.sql
-- Description: Triển khai US-21, US-04, US-60, TECH-07
--              1. Bổ sung trường quản lý bảo mật PIN & brute-force vào bảng users
--              2. Tạo bảng user_sessions quản lý phiên làm việc & thiết bị
--              3. Tạo bảng audit_logs ghi nhận lịch sử kiểm toán bảo mật bất biến
-- ====================================================================

-- 1. Bổ sung các cột bảo mật cho bảng users
ALTER TABLE users
    ADD COLUMN IF NOT EXISTS credential_type VARCHAR(10) NOT NULL DEFAULT 'PIN',
    ADD COLUMN IF NOT EXISTS failed_attempts INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS locked_until TIMESTAMPTZ NULL,
    ADD COLUMN IF NOT EXISTS must_change_pin BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS pin_changed_at TIMESTAMPTZ NULL;

COMMENT ON COLUMN users.credential_type IS 'Loại thông tin đăng nhập: PIN (POS) hoặc PASSWORD (Web Admin)';
COMMENT ON COLUMN users.failed_attempts IS 'Số lần nhập sai PIN liên tiếp (reset về 0 khi đăng nhập thành công)';
COMMENT ON COLUMN users.locked_until IS 'Thời điểm hết hạn khóa tạm thời sau 5 lần nhập sai liên tiếp';
COMMENT ON COLUMN users.must_change_pin IS 'Cờ ép buộc đổi mã PIN ở lần đăng nhập tiếp theo';
COMMENT ON COLUMN users.pin_changed_at IS 'Thời điểm đổi mã PIN gần nhất';

-- Index phục vụ kiểm tra trạng thái khóa
CREATE INDEX IF NOT EXISTS idx_users_locked_until ON users (locked_until) WHERE locked_until IS NOT NULL;

-- 2. Tạo bảng user_sessions quản lý chi tiết phiên làm việc
CREATE TABLE IF NOT EXISTS user_sessions (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    device_id UUID NULL,
    jti VARCHAR(100) NOT NULL,
    ip_address VARCHAR(45) NULL,
    user_agent VARCHAR(255) NULL,
    issued_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ NULL,
    revoked_reason VARCHAR(50) NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_user_sessions_jti UNIQUE (jti)
);

CREATE INDEX IF NOT EXISTS idx_user_sessions_user_id ON user_sessions (user_id);
CREATE INDEX IF NOT EXISTS idx_user_sessions_tenant_id ON user_sessions (tenant_id);
CREATE INDEX IF NOT EXISTS idx_user_sessions_active ON user_sessions (user_id, revoked_at) WHERE revoked_at IS NULL;

-- 3. Tạo bảng audit_logs ghi vết lịch sử bảo mật (US-60)
CREATE TABLE IF NOT EXISTS audit_logs (
    id UUID PRIMARY KEY DEFAULT uuid_generate_v4(),
    tenant_id UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    user_id UUID NULL REFERENCES users(id) ON DELETE SET NULL,
    action VARCHAR(50) NOT NULL,
    entity_name VARCHAR(50) NOT NULL,
    entity_id UUID NOT NULL,
    details JSONB NULL,
    ip_address VARCHAR(45) NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_audit_logs_tenant_created ON audit_logs (tenant_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_audit_logs_entity ON audit_logs (entity_name, entity_id);
CREATE INDEX IF NOT EXISTS idx_audit_logs_action ON audit_logs (action);
```

---

## 🔌 5. Đặc Tả Chi Tiết REST APIs (API Contract)

### 5.1. Bảng Tổng Hợp Tuyến Đường

| Phương thức | URI Endpoint | Quyền truy cập | Mô tả nghiệp vụ |
| :--- | :--- | :--- | :--- |
| `PATCH` | `/api/v1/auth/staffs/{id}/lock` | `@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")` | Khóa tài khoản nhân viên, thu hồi token tức thời trên Redis & Sessions |
| `PATCH` | `/api/v1/auth/staffs/{id}/unlock` | `@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")` | Mở khóa nhân viên, reset số lần nhập sai, xóa Redis Blacklist |
| `POST` | `/api/v1/auth/staffs/{id}/reset-pin` | `@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")` | Đặt lại PIN tạm thời, set `must_change_pin=true`, thu hồi phiên cũ |
| `POST` | `/api/v1/auth/staffs/change-pin` | `@PreAuthorize("isAuthenticated()")` | Nhân viên tự đổi mã PIN mới (nhập oldPin, newPin, confirmNewPin) |
| `POST` | `/api/v1/auth/staffs/login` | Public (kèm `X-Tenant-Id`) | Đăng nhập POS có chống brute-force (5 lần sai -> khóa 5 phút), trả cờ `mustChangePin` |

---

### 5.2. Chi Tiết Request / Response Payloads

#### 1. Khóa Nhân Viên: `PATCH /api/v1/auth/staffs/{id}/lock`
* **Request Header:** `Authorization: Bearer <token_quan_ly>`
* **Request Body (Tùy chọn):**
```json
{
  "reason": "Nhân viên nghỉ việc không bàn giao ca"
}
```
* **Response Body (200 OK):**
```json
{
  "success": true,
  "code": 200,
  "message": "Staff account locked and sessions revoked successfully",
  "data": {
    "userId": "a1b2c3d4-e5f6-7a8b-9c0d-1e2f3a4b5c6d",
    "status": "LOCKED",
    "revokedSessionsCount": 2,
    "lockedAt": "2026-10-29T14:30:00Z"
  }
}
```
* **Lỗi (400 Bad Request):** Cố tình khóa `OWNER` duy nhất:
```json
{
  "success": false,
  "code": 400,
  "message": "Cannot lock the primary owner of a store",
  "errors": null
}
```

#### 2. Mở Khóa Nhân Viên: `PATCH /api/v1/auth/staffs/{id}/unlock`
* **Request Header:** `Authorization: Bearer <token_quan_ly>`
* **Response Body (200 OK):**
```json
{
  "success": true,
  "code": 200,
  "message": "Staff account unlocked successfully",
  "data": {
    "userId": "a1b2c3d4-e5f6-7a8b-9c0d-1e2f3a4b5c6d",
    "status": "ACTIVE",
    "failedAttempts": 0,
    "lockedUntil": null
  }
}
```

#### 3. Quản Lý Reset PIN: `POST /api/v1/auth/staffs/{id}/reset-pin`
* **Request Header:** `Authorization: Bearer <token_quan_ly>`
* **Request Body (Tùy chọn PIN chỉ định hoặc để null để hệ thống tự sinh ngẫu nhiên):**
```json
{
  "customPin": null
}
```
* **Response Body (200 OK):**
```json
{
  "success": true,
  "code": 200,
  "message": "PIN reset successfully. Temporary PIN issued.",
  "data": {
    "userId": "a1b2c3d4-e5f6-7a8b-9c0d-1e2f3a4b5c6d",
    "username": "thungan01",
    "temporaryPin": "8391",
    "mustChangePin": true
  }
}
```

#### 4. Nhân Viên Tự Đổi PIN: `POST /api/v1/auth/staffs/change-pin`
* **Request Header:** `Authorization: Bearer <token_nhan_vien>`
* **Request Body:**
```json
{
  "oldPin": "8391",
  "newPin": "6249",
  "confirmNewPin": "6249"
}
```
* **Response Body (200 OK):**
```json
{
  "success": true,
  "code": 200,
  "message": "PIN changed successfully",
  "data": {
    "pinChangedAt": "2026-10-29T14:35:00Z"
  }
}
```
* **Lỗi (400 Bad Request):** PIN cũ sai / PIN mới trùng PIN cũ / Xác nhận PIN không khớp:
```json
{
  "success": false,
  "code": 400,
  "message": "Mã PIN cũ không chính xác",
  "errors": null
}
```

#### 5. Đăng Nhập POS Có Bảo Vệ: `POST /api/v1/auth/staffs/login`
* **Request Header:** `X-Tenant-Id: <tenant_id>`
* **Request Body:**
```json
{
  "username": "thungan01",
  "pin": "6249"
}
```
* **Response Body (200 OK):**
```json
{
  "success": true,
  "code": 200,
  "message": "Staff authenticated successfully",
  "data": {
    "userId": "a1b2c3d4-e5f6-7a8b-9c0d-1e2f3a4b5c6d",
    "username": "thungan01",
    "fullName": "Trần Thị Thu Ngân",
    "role": "CASHIER",
    "token": "eyJhbGciOiJSUzI1NiIs...",
    "tokenType": "Bearer",
    "expiresIn": 86400,
    "mustChangePin": false
  }
}
```
* **Lỗi khi bị khóa tạm do Brute-force (403 Forbidden):**
```json
{
  "success": false,
  "code": 403,
  "message": "Tài khoản đang bị tạm khóa do nhập sai PIN 5 lần liên tiếp. Vui lòng thử lại sau 4 phút hoặc liên hệ Quản lý.",
  "errors": {
    "lockedUntil": "2026-10-29T14:40:00Z",
    "remainingSeconds": 240
  }
}
```

---

## 🛡️ 6. Nâng Cấp API Gateway: Kiểm Tra Blacklist Đa Tầng (TECH-07)

Trong [`api-gateway/src/main/java/com/bf/gateway/filter/JwtAuthGlobalFilter.java`](file:///d:/bf-backend-core/api-gateway/src/main/java/com/bf/gateway/filter/JwtAuthGlobalFilter.java), nâng cấp logic kiểm tra Blacklist sang kiểm tra đa tầng không khóa (Reactive Pipeline):

```java
// Bóc tách claims từ JWT
String jti = jwt.getId();
String userId = jwt.getSubject();
String tenantId = jwt.getClaimAsString("tenant_id");

// Tạo danh sách các key Blacklist cần kiểm tra đồng thời trong Redis (O(1))
List<String> blacklistKeys = new ArrayList<>();
if (jti != null && !jti.isBlank()) {
    blacklistKeys.add("blacklist:token:" + jti);
}
if (userId != null && !userId.isBlank()) {
    blacklistKeys.add("blacklist:user:" + userId);
}
if (tenantId != null && !tenantId.isBlank()) {
    blacklistKeys.add("blacklist:tenant:" + tenantId); // TECH-07
}

// Kiểm tra song song với độ trễ < 1ms
return redisTemplate.count(blacklistKeys)
    .defaultIfEmpty(0L)
    .onErrorReturn(0L)
    .flatMap(count -> {
        if (count > 0) {
            log.warn("[AUTH GATEWAY] Blocked request: matched {} active blacklist rule(s) (jti={}, userId={}, tenantId={})",
                    count, jti, userId, tenantId);
            return writeUnauthorizedResponse(exchange, "Access denied: session revoked or account/tenant suspended", path);
        }
        
        // Tiếp tục Header Sanitization & Enrichment và chuyển tiếp request downstream...
    });
```

---

## 🗂️ 7. Phân Rã Công Việc Kỹ Thuật (WBS - Subtasks Breakdown)

| Task Code | Tiêu đề công việc | Phân hệ (Module) | Trọng tâm kỹ thuật |
| :---: | :--- | :---: | :--- |
| **TASK-US21-01** | Flyway Migration V7 & JPA Entities | `auth-service` | `V7__add_staff_security_and_sessions.sql`, Entity `User`, `UserSession`, `AuditLog` |
| **TASK-US21-02** | DTOs & Validation Design | `auth-service` | Java 21 Records: `ChangePinRequest`, `ResetPinRequest`, `ResetPinResponse`, `LockStaffResponse` |
| **TASK-US21-03** | Repositories & Audit Service | `auth-service` | `UserSessionRepository`, `AuditLogRepository`, `AuditLogService` (ghi log bất biến JSONB) |
| **TASK-US21-04** | Nâng cấp `TokenRevocationService` | `auth-service` | Hỗ trợ `revokeUser()`, `unrevokeUser()`, `revokeTenant()`, `revokeSessions()` qua Redis Pipeline |
| **TASK-US21-05** | Nghiệp vụ Core `StaffServiceImpl` | `auth-service` | Logic `lockStaff`, `unlockStaff`, `resetPin`, `changePin`, brute-force counter tại `loginStaff` |
| **TASK-US21-06** | REST Controllers & Security Guards | `auth-service` | Endpoints `StaffController`, bảo vệ bằng `@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")` |
| **TASK-US21-07** | Nâng cấp API Gateway `JwtAuthGlobalFilter` | `api-gateway` | Reactive Multi-key check (`token`, `user`, `tenant`), xử lý lỗi graceful fallback |
| **TASK-US21-08** | Automated Testing Suite | `auth-service`, `api-gateway` | Unit test Mockito, Integration test Spring Security, Gateway filter reactive test |
| **TASK-US21-09** | OpenAPI Specs & Hướng dẫn Frontend | Docs & Specs | Cung cấp tài liệu Swagger UI và hướng dẫn tích hợp Modal Ép đổi PIN trên POS Frontend |

---

## 🧪 8. Kế Hoạch Kiểm Thử Toàn Diện (Test Matrix & Verification)

### 8.1. Ma trận kiểm thử (Test Matrix)

| Mã Test | Loại Test | Kịch bản kiểm thử | Kết quả kỳ vọng |
| :---: | :---: | :--- | :--- |
| **TC-01** | Unit | Khóa tài khoản nhân viên thông thường | Cập nhật `status = LOCKED`, push Redis `blacklist:user`, thu hồi session, ghi audit log |
| **TC-02** | Unit | Cố tình khóa tài khoản `OWNER` duy nhất | Ném ngoại lệ `BadRequestException` ("Cannot lock the primary owner..."), không khóa DB |
| **TC-03** | Unit | Khóa tài khoản OWNER phụ khi có >= 2 OWNER | Thành công, tài khoản bị khóa bình thường |
| **TC-04** | Unit | Mở khóa nhân viên | `status = ACTIVE`, `failed_attempts = 0`, xóa key Redis, nhân viên đăng nhập lại được |
| **TC-05** | Unit | Reset PIN nhân viên (tự sinh ngẫu nhiên) | Sinh mã PIN 4-6 số, hash BCrypt, set `mustChangePin = true`, thu hồi các session cũ |
| **TC-06** | Unit | Nhân viên tự đổi PIN với oldPin đúng | Cập nhật hash mới, set `mustChangePin = false`, `pin_changed_at` được gán timestamp |
| **TC-07** | Unit | Nhân viên tự đổi PIN nhưng sai oldPin | Báo lỗi `400 Bad Request` ("Mã PIN cũ không chính xác") |
| **TC-08** | Unit | Nhân viên đổi PIN mới trùng PIN cũ hoặc confirm sai | Báo lỗi `400 Bad Request` tương ứng |
| **TC-09** | Unit | Đăng nhập sai PIN lần 1..4 | Tăng `failedAttempts`, không khóa, trả lỗi chung 401 |
| **TC-10** | Unit | Đăng nhập sai PIN lần thứ 5 liên tiếp | Đặt `lockedUntil = now + 5 phút`, trả lỗi khóa tạm |
| **TC-11** | Unit | Đăng nhập khi `lockedUntil > now` | Từ chối ngay lập tức, trả lỗi 403 kèm số phút còn lại |
| **TC-12** | Unit | Quản lý mở khóa tài khoản đang bị khóa tạm do brute-force | Tài khoản hết khóa ngay mà không cần đợi hết 5 phút |
| **TC-13** | Integration | API Gateway chặn request khi `blacklist:user` tồn tại | Request đến downstream bị chặn với mã `401 Unauthorized` |
| **TC-14** | Integration | API Gateway chặn request khi `blacklist:tenant` tồn tại | Toàn bộ request thuộc gian hàng bị chặn với mã `401 Unauthorized` |
| **TC-15** | Security | Nhân viên thường cố gọi API `lockStaff` hoặc `resetPin` | Bị chặn bởi Spring Security với mã `403 Access Denied` |

---

## 🏁 9. Checklist Định Nghĩa Hoàn Thành (Definition of Done - DoD)

- [ ] **Flyway Migration:** File `V7__add_staff_security_and_sessions.sql` áp dụng thành công trên CSDL `auth_db` không có xung đột.
- [ ] **Entities & Repositories:** Các thực thể `User`, `UserSession`, `AuditLog` và các Repository tương ứng được ánh xạ hoàn chỉnh.
- [ ] **Business Logic:** Toàn bộ 5 luồng nghiệp vụ (Lock, Unlock, Reset PIN, Change PIN, Brute-force Login) hoạt động chính xác theo tiêu chí AC.
- [ ] **Gateway Protection:** `JwtAuthGlobalFilter` kiểm tra song song 3 tầng Blacklist trên Redis không làm tăng độ trễ (> 2ms).
- [ ] **Data Integrity:** Lịch sử đơn hàng, ca trực của nhân viên đã khóa vẫn nguyên vẹn.
- [ ] **Audit Trail:** Bảng `audit_logs` ghi nhận đầy đủ hành động, IP và thông tin người thực hiện.
- [ ] **Automated Tests:** 100% test cases trong Test Matrix pass xanh (`./gradlew test`).
- [ ] **Code Quality:** Không có cảnh báo bảo mật, không hardcode mật khẩu, tuân thủ chuẩn SonarQube/Checkstyle.
