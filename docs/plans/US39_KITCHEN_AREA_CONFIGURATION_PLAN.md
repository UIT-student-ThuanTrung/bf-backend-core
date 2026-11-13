# KẾ HOẠCH TRIỂN KHAI KỸ THUẬT: US-39 (EP04)
## Cấu Hình Khu Vực Chế Biến (Bếp, Bar...) Và Gán Món Vào Từng Khu Vực

> **Mã User Story:** US-39 (`#109`)  
> **Epic:** EP04 - Bếp / Bar (KDS)  
> **Use Case liên quan:** UC-09, UC-21  
> **Quyết định kiến trúc liên quan:** QĐ-11 (Vai trò KITCHEN dùng chung cho Bếp và Bar)  
> **Service phụ trách:** `kitchen-service` (Port: 8086)  
> **Cơ sở dữ liệu:** `kitchen_db` (PostgreSQL)  
> **Trạng thái:** Kế hoạch chi tiết theo từng Phase (Ready for Implementation)

---

## 1. MỤC TIÊU & TIÊU CHÍ CHẤP NHẬN (ACCEPTANCE CRITERIA)

### 1.1. Mục tiêu nghiệp vụ
Cho phép **Chủ cửa hàng (OWNER)** hoặc **Quản lý (MANAGER)** trên Web Admin thiết lập danh sách các khu vực chế biến (Bếp nóng, Bếp lạnh, Quầy Bar, Tráng miệng...) trong từng chi nhánh, cấu hình thiết bị phần cứng (Máy in phiếu bếp, màn hình KDS), và phân công danh mục món / từng món ăn cụ thể vào các khu vực chế biến tương ứng. Điều này đảm bảo khi Thu ngân gửi bếp (US-10/UC-11), các dòng món được định tuyến tự động và chính xác tới đúng nơi chế biến (Phở về Bếp, Cà phê về Bar).

### 1.2. Tiêu chí chấp nhận (Given / When / Then)
* **Given (Cho trước):** Người dùng đăng nhập tài khoản có quyền `OWNER` hoặc `MANAGER`, truy cập Web Admin > Khu vực chế biến.
* **When (Khi):**
  1. Tạo khu vực chế biến kèm tên, mã khu vực, máy in và màn hình KDS tương ứng.
  2. Gán từng món hoặc toàn bộ nhóm danh mục món vào khu vực chế biến.
  3. Chỉ định đúng **1 khu vực mặc định** cho mỗi chi nhánh.
  4. Phân quyền một hoặc nhiều khu vực chế biến cho các tài khoản có vai trò `KITCHEN` (theo QĐ-11).
* **Then (Thì):** Hệ thống lưu trữ an toàn đa chi nhánh / đa tenant, đồng thời cung cấp API nội bộ cho `order-service` / `kitchen-service` định tuyến phiếu chế biến real-time.

### 1.3. Tiêu chí bổ sung & Ngoại lệ
1. **Nhiều khu vực chế biến:** Hỗ trợ linh hoạt nhiều khu vực (Bếp nóng, Bếp lạnh, Bar, Bakery, Tráng miệng...).
2. **Khu vực mặc định (Default Prep Area):** Món ăn chưa được gán khu vực chế biến sẽ tự động điều hướng về khu vực mặc định này.
3. **Ưu tiên gán món (Routing Priority):** Món được cấu hình đích danh (Product-level) sẽ ghi đè cấu hình của Nhóm danh mục (Category-level).
4. **QĐ-11 (Vai trò KITCHEN dùng chung):** Tài khoản vai trò `KITCHEN` được gán vào một hoặc nhiều khu vực chế biến. Khi thiết bị KDS tại quầy vào ca, nhân viên chọn khu vực chế biến muốn tiếp nhận phiếu.

---

## 2. THIẾT KẾ CƠ SỞ DỮ LIỆU (`kitchen_db`)

### 2.1. Sơ đồ thực thể ERD

```mermaid
erDiagram
    prep_areas ||--o{ prep_area_product_mappings : "chứa quy tắc gán món"
    prep_areas ||--o{ staff_prep_area_assignments : "phân quyền nhân viên"

    prep_areas {
        UUID id PK
        UUID tenant_id
        UUID branch_id
        VARCHAR(30) area_code
        VARCHAR(100) area_name
        VARCHAR(60) printer_name
        VARCHAR(45) printer_ip
        INTEGER printer_port
        UUID kds_device_id
        BOOLEAN is_default
        BOOLEAN is_active
        INTEGER sort_order
        TIMESTAMP created_at
        TIMESTAMP updated_at
    }

    prep_area_product_mappings {
        UUID id PK
        UUID tenant_id
        UUID branch_id
        UUID prep_area_id FK
        VARCHAR(20) target_type
        UUID target_id
        INTEGER priority
        TIMESTAMP created_at
    }

    staff_prep_area_assignments {
        UUID id PK
        UUID tenant_id
        UUID branch_id
        UUID user_id
        UUID prep_area_id FK
        TIMESTAMP created_at
    }
```

### 2.2. Chi tiết các bảng CSDL

#### Bảng `prep_areas` (Khu vực chế biến)
* `id` (UUID, PK): Mã định danh duy nhất.
* `tenant_id` (UUID, NOT NULL): Phân lập tenant.
* `branch_id` (UUID, NOT NULL): Phân lập chi nhánh.
* `area_code` (VARCHAR(30), NOT NULL): Mã khu vực (VD: `BAR`, `BEP_NONG`, `BEP_LANH`). Unique theo `(tenant_id, branch_id, area_code)`.
* `area_name` (VARCHAR(100), NOT NULL): Tên hiển thị (VD: "Quầy Pha Chế Bar", "Bếp Nóng Tầng 1").
* `printer_name` (VARCHAR(60)): Tên máy in bill/phiếu bếp kết nối.
* `printer_ip` (VARCHAR(45)): Địa chỉ IP máy in nhiệt ESC/POS nội bộ trong mạng LAN.
* `printer_port` (INTEGER): Cổng kết nối máy in (mặc định 9100).
* `kds_device_id` (UUID): ID màn hình/thiết bị KDS tương ứng nếu có.
* `is_default` (BOOLEAN, NOT NULL DEFAULT FALSE): Đánh dấu khu vực mặc định. Mỗi chi nhánh chỉ có đúng 1 khu `is_default = true`.
* `is_active` (BOOLEAN, NOT NULL DEFAULT TRUE): Trạng thái hoạt động.
* `sort_order` (INTEGER, NOT NULL DEFAULT 0): Thứ tự hiển thị.

#### Bảng `prep_area_product_mappings` (Quy tắc gán món)
* `id` (UUID, PK).
* `tenant_id`, `branch_id` (UUID, NOT NULL).
* `prep_area_id` (UUID, FK -> `prep_areas.id`).
* `target_type` (VARCHAR(20), NOT NULL): Loại đối tượng gán (`CATEGORY` hoặc `PRODUCT`).
* `target_id` (UUID, NOT NULL): ID của Category hoặc Product. Unique theo `(tenant_id, branch_id, target_type, target_id)`.
* `priority` (INTEGER, NOT NULL DEFAULT 0): Mức độ ưu tiên (`PRODUCT` = 10, `CATEGORY` = 5).

#### Bảng `staff_prep_area_assignments` (Phân quyền nhân viên Bếp/Bar theo QĐ-11)
* `id` (UUID, PK).
* `tenant_id`, `branch_id` (UUID, NOT NULL).
* `user_id` (UUID, NOT NULL): ID tài khoản nhân viên (vai trò `KITCHEN`).
* `prep_area_id` (UUID, FK -> `prep_areas.id`).
* Unique constraint: `(tenant_id, branch_id, user_id, prep_area_id)`.

---

## 3. THIẾT KẾ RESTful APIs & INTERNAL CONTRACTS

### 3.1. API Dành Cho Web Admin (Chủ quán & Quản lý)

| Phương thức | Đường dẫn API | Quyền truy cập | Mô tả |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/kitchen/prep-areas` | `OWNER`, `MANAGER`, `KITCHEN` | Lấy danh sách các khu vực chế biến theo chi nhánh |
| `POST` | `/api/v1/kitchen/prep-areas` | `OWNER`, `MANAGER` | Tạo mới khu vực chế biến (kèm máy in / KDS) |
| `GET` | `/api/v1/kitchen/prep-areas/{id}` | `OWNER`, `MANAGER` | Lấy thông tin chi tiết một khu vực chế biến |
| `PUT` | `/api/v1/kitchen/prep-areas/{id}` | `OWNER`, `MANAGER` | Cập nhật khu vực (tên, máy in, KDS, đổi khu mặc định) |
| `DELETE`| `/api/v1/kitchen/prep-areas/{id}` | `OWNER`, `MANAGER` | Xóa/ẩn khu vực (Không xóa khu mặc định hoặc đang có đơn) |
| `POST` | `/api/v1/kitchen/prep-areas/{id}/mappings` | `OWNER`, `MANAGER` | Gán danh sách món hoặc nhóm danh mục vào khu vực |
| `DELETE`| `/api/v1/kitchen/prep-areas/{id}/mappings/{mappingId}` | `OWNER`, `MANAGER` | Hủy gán món khỏi khu vực chế biến |
| `GET` | `/api/v1/kitchen/prep-areas/{id}/mappings` | `OWNER`, `MANAGER` | Lấy danh sách các món/nhóm món đang thuộc khu vực này |

### 3.2. API Phân Quyền & Đăng Nhập KDS (Theo QĐ-11)

| Phương thức | Đường dẫn API | Quyền truy cập | Mô tả |
| :--- | :--- | :--- | :--- |
| `GET` | `/api/v1/kitchen/prep-areas/my-stations` | `KITCHEN`, `MANAGER`, `OWNER` | Danh sách khu vực nhân viên được phân công để chọn khi vào ca KDS |
| `POST` | `/api/v1/kitchen/staff-assignments` | `OWNER`, `MANAGER` | Phân công tài khoản nhân viên vào một hoặc nhiều khu vực chế biến |

### 3.3. API Nội Bộ (Internal Service Routing cho `order-service`)

| Phương thức | Đường dẫn API | Xác thực | Mô tả |
| :--- | :--- | :--- | :--- |
| `POST` | `/internal/v1/kitchen/route-items` | `X-Internal-Secret` | Nhận danh sách các món trong đơn hàng và phân loại trả về danh sách theo từng khu vực chế biến (`prepAreaId`, `printerIp`, `items`) |

---

## 4. KẾ HOẠCH TRIỂN KHAI THEO TỪNG PHASE

```mermaid
flowchart TD
    P1["Phase 1: Khởi tạo module kitchen-service & CSDL Flyway"] --> P2["Phase 2: Domain Entities & Repositories"]
    P2 --> P3["Phase 3: CRUD Prep Area & Cấu hình máy in/KDS"]
    P3 --> P4["Phase 4: Thuật toán & API Gán món / Nhóm món"]
    P4 --> P5["Phase 5: Phân quyền tài khoản KITCHEN & Đăng nhập KDS (QĐ-11)"]
    P5 --> P6["Phase 6: API Nội bộ Định tuyến phiếu chế biến & API Gateway Routing"]
    P6 --> P7["Phase 7: Kiểm thử tự động (Unit/Integration) & Nghiệm thu"]
```

### Phase 1: Khởi tạo Module `kitchen-service` & Hạ Tầng CSDL
* **Mục tiêu:** Xây dựng khung dự án `kitchen-service` sẵn sàng chạy độc lập trong cụm Microservices.
* **Các công việc cụ thể:**
  1. Cấu hình `kitchen-service/build.gradle` (Spring Web, Spring Security, Data JPA, Postgres, Flyway, Validation, Lombok, MapStruct, OpenAPI Swagger).
  2. Tạo cấu trúc thư mục chuẩn `com.bf.kitchen.*`.
  3. Tạo file cấu hình `application.yml` (Port `8086`, kết nối CSDL `kitchen_db`).
  4. Viết script migration `V1__init_kitchen_schema.sql` tạo 3 bảng: `prep_areas`, `prep_area_product_mappings`, `staff_prep_area_assignments`.
  5. Đăng ký database `kitchen_db` trong `infra/init-databases.sql` (đã có).

### Phase 2: Domain Entities, Repositories & Base Multitenancy
* **Mục tiêu:** Cài đặt các thực thể nghiệp vụ kế thừa bộ lọc đa tenant (`BaseBranchEntity`) từ `common-library`.
* **Các công việc cụ thể:**
  1. Tạo entity `PrepArea.java`, `PrepAreaProductMapping.java`, `StaffPrepAreaAssignment.java`.
  2. Tạo `PrepAreaRepository`:
     * `findByBranchIdAndIsActiveTrueOrderBySortOrderAsc(...)`
     * `findByBranchIdAndIsDefaultTrue(...)`
     * `existsByBranchIdAndAreaCode(...)`
  3. Tạo `PrepAreaProductMappingRepository`:
     * `findByBranchIdAndPrepAreaId(...)`
     * `findByBranchIdAndTargetTypeAndTargetId(...)`
  4. Tạo `StaffPrepAreaAssignmentRepository`:
     * `findByBranchIdAndUserId(...)`

### Phase 3: Core CRUD APIs Quản Lý Khu Vực Chế Biến
* **Mục tiêu:** Cung cấp đầy đủ các endpoint quản lý khu vực bếp/bar cho Web Admin.
* **Các công việc cụ thể:**
  1. Tạo DTOs: `CreatePrepAreaRequest`, `UpdatePrepAreaRequest`, `PrepAreaResponse`.
  2. Tạo MapStruct `PrepAreaMapper`.
  3. Cài đặt `PrepAreaService` & `PrepAreaServiceImpl`:
     * Tạo khu vực: kiểm tra trùng mã `areaCode` trong chi nhánh.
     * Cập nhật khu vực: xử lý cờ `isDefault` (nếu đặt một khu là default thì tự động bỏ default ở các khu khác cùng chi nhánh).
     * Xóa khu vực: kiểm tra không cho xóa khu vực đang là khu mặc định.
  4. Tạo `PrepAreaController` tích hợp kiểm tra bảo mật `@PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")`.

### Phase 4: Nghiệp Vụ Gán Món / Danh Mục Món Vào Khu Vực (Product Routing)
* **Mục tiêu:** Cho phép gán linh hoạt theo từng món ăn hoặc toàn bộ danh mục; cài đặt thuật toán định tuyến phân giải khu vực.
* **Các công việc cụ thể:**
  1. Tạo DTOs: `AssignMappingRequest`, `PrepAreaMappingResponse`.
  2. Cài đặt logic gán món trong `PrepAreaService`:
     * Đảm bảo một món hoặc danh mục chỉ được gán vào 1 khu vực chế biến duy nhất trong cùng chi nhánh.
     * Hỗ trợ gán hàng loạt (Batch assign).
  3. Cài đặt hàm giải thuật định tuyến `resolvePrepArea(UUID branchId, UUID productId, UUID categoryId)`:
     * *Bước 1:* Tìm theo `(PRODUCT, productId)` $\rightarrow$ Trả về khu vực nếu khớp.
     * *Bước 2:* Nếu không có, tìm theo `(CATEGORY, categoryId)` $\rightarrow$ Trả về khu vực nếu khớp.
     * *Bước 3:* Nếu không có, lấy khu vực mặc định `isDefault = true` của chi nhánh.

### Phase 5: Phân Quyền Tài Khoản KITCHEN & Lựa Chọn Trạm KDS (QĐ-11)
* **Mục tiêu:** Thực thi quyết định kiến trúc QĐ-11 — vai trò KITCHEN dùng chung cho cả Bếp và Bar, thiết bị KDS chọn trạm khi đăng nhập.
* **Các công việc cụ thể:**
  1. Tạo DTOs: `AssignStaffRequest`, `StaffAssignmentResponse`.
  2. Cài đặt API `POST /api/v1/kitchen/staff-assignments`: Cho phép gán tài khoản nhân viên vào danh sách các khu vực phụ trách.
  3. Cài đặt API `GET /api/v1/kitchen/prep-areas/my-stations`: Trả về danh sách khu vực mà tài khoản nhân viên hiện tại có quyền thao tác để KDS hiển thị màn hình chọn trạm (Station Picker).

### Phase 6: API Nội Bộ Định Tuyến Phiếu Chế Biến & API Gateway Integration
* **Mục tiêu:** Kết nối luồng dữ liệu liên dịch vụ từ `order-service` sang `kitchen-service`.
* **Các công việc cụ thể:**
  1. Tạo `InternalPrepRoutingController` tại `/internal/v1/kitchen/route-items` bảo vệ bởi `X-Internal-Secret`.
  2. Đầu vào: Danh sách `{ orderItemId, productId, categoryId, productName, quantity, note, options }`.
  3. Đầu ra: Gom nhóm theo từng `PrepArea` `{ prepAreaId, areaName, printerIp, printerPort, items: [...] }`.
  4. Cấu hình định tuyến tại `api-gateway/src/main/resources/application.yml`:
     * Route API: `/api/v1/kitchen/**` $\rightarrow$ `http://localhost:8086`.
     * Route Docs: `/v3/api-docs/kitchen-service` $\rightarrow$ `http://localhost:8086`.
     * Bổ sung Kitchen Service vào Swagger UI aggregations.

### Phase 7: Kiểm Thử Tự Động (Unit & Integration Tests) & Nghiệm Thu
* **Mục tiêu:** Đảm bảo toàn bộ nghiệp vụ hoạt động ổn định và đạt chuẩn kiểm thử tự động 100%.
* **Các kịch bản kiểm thử:**
  1. `TC-01`: Tạo khu vực chế biến thành công, kiểm tra tính duy nhất của mã khu vực.
  2. `TC-02`: Đảm bảo mỗi chi nhánh luôn có duy nhất 1 khu vực mặc định (`isDefault`).
  3. `TC-03`: Gán món thành công; kiểm tra một món không bị gán trùng vào 2 khu vực khác nhau.
  4. `TC-04`: Kiểm tra thuật toán định tuyến: Product Override $\rightarrow$ Category Mapping $\rightarrow$ Default Prep Area.
  5. `TC-05`: Kiểm tra bảo vệ không cho xóa khu vực mặc định.
  6. `TC-06`: Kiểm tra phân quyền nhân viên KITCHEN và lấy danh sách khu vực được phép truy cập theo QĐ-11.
  7. `TC-07`: Kiểm tra API nội bộ `/internal/v1/kitchen/route-items` với secret header.

---

## 5. ĐỊNH NGHĨA HOÀN THÀNH (DEFINITION OF DONE - DOD)
- [ ] Mã nguồn `kitchen-service` biên dịch không lỗi, tuân thủ kiến trúc microservice chung.
- [ ] File migration Flyway `V1__init_kitchen_schema.sql` thực thi chính xác trên PostgreSQL.
- [ ] Toàn bộ các API công khai và nội bộ được viết tài liệu OpenAPI Swagger đầy đủ.
- [ ] Toàn bộ bộ Unit Test & Integration Test đạt tỷ lệ Pass 100%.
- [ ] API Gateway chuyển tiếp thông suốt các request tới `kitchen-service`.
- [ ] Sẵn sàng tích hợp cho **US-10 (Đẩy phiếu xuống KDS theo thời gian thực)** và **US-21 (Vận hành màn hình KDS Bếp/Bar)**.
