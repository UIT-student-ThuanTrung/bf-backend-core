# Kế hoạch Triển khai US-05: Khai báo Danh mục món ăn, Topping và Thuộc tính tùy chọn

> [!IMPORTANT]
> **CẬP NHẬT KIẾN TRÚC DB v5 (2026):**
> Cột `options_config` (JSONB) và GIN Index đã chính thức được **loại bỏ (deprecated & dropped)** và thay thế hoàn toàn bằng **Mô hình Quan hệ Chuẩn hóa 100%**:
> 1. `product_variants`: Kích cỡ và giá cơ sở của món (`size_code`, `size_name`, `base_price`, `sort_order`).
> 2. `option_groups`: Nhóm tùy chọn (`group_code`, `group_name`, `selection_type`, `min_select`, `max_select`).
> 3. `option_items`: Chi tiết tùy chọn (`item_code`, `item_name`, `price_delta`, `is_topping`, `sort_order`).
> 4. `product_option_groups`: Bảng liên kết nhiều - nhiều giữa món ăn và nhóm tùy chọn.
> Sự thay đổi này giúp `recipe-service` liên kết trực tiếp định lượng theo từng `product_variant_id` và `order-service` lưu snapshot món bán chính xác tuyệt đối.

---

## 1. Tổng quan & Ngữ cảnh Nghiệp vụ (Business Context & Goals)

### 1.1. Đối tượng & Nhu cầu (User Story)
* **Actor:** Chủ cửa hàng (`OWNER`) đã đăng nhập vào hệ thống Web Admin của gian hàng.
* **Mục tiêu:** Thêm mới/chỉnh sửa danh mục món ăn (Category), thiết lập thông tin món bán (Product), gán giá bán niêm yết, phân loại Topping và cấu hình danh sách thuộc tính tùy chọn linh hoạt (Size, mức Đường, mức Đá, danh sách Topping đi kèm) được đóng gói trong trường `options_config` định dạng JSONB.
* **Lý do & Giá trị nghiệp vụ (Why & Business Value):**
  - Trong ngành F&B (đặc biệt là trà sữa, cà phê, quán ăn), một món ăn không cố định mà có nhiều biến thể và tùy biến đi kèm theo sở thích của khách hàng (ví dụ: Trà sữa Tắc - Size L, 50% đường, 70% đá, thêm Trân châu đen và Thạch dừa).
  - Thay vì tạo hàng chục món lẻ cho từng biến thể dẫn đến phình to cơ sở dữ liệu, kiến trúc đóng gói tùy chọn vào trường **JSONB** với **GIN Index** cho phép mô hình hóa cực kỳ linh hoạt, hỗ trợ truy vấn siêu tốc (<150ms) cho máy POS thu ngân khi tải thực đơn và chọn món.
  - Đây là nền tảng dữ liệu cốt lõi cho các phân hệ tiếp theo:
    - **US-06 (Recipe Engine):** Gắn định lượng nguyên liệu thô vào `selling_product_id` (món chính & topping).
    - **US-08 (POS Order):** Thu ngân chọn món kèm Topping/đường/đá, đóng gói snapshot sang đơn hàng.
    - **US-10 & US-11 (Kitchen KDS):** Nhân viên Bar/Bếp nhận đúng ghi chú chế biến từ các options đã chọn.

### 1.2. Tiêu chí Nghiệm thu (Acceptance Criteria - Given / When / Then)
* **Given (Cho trước):** Chủ cửa hàng đã đăng nhập Web Admin với quyền `OWNER` và mở trang **"Quản lý Thực đơn"** (`/admin/menu`).
* **When (Khi):** 
  1. Thêm mới danh mục món ăn (Category) nếu chưa có (ví dụ: `Trà sữa`, `Cà phê`, `Topping`).
  2. Thêm món ăn mới (ví dụ: `Trà sữa Tắc`), nhập giá bán (ví dụ: `35.000 VND`), chọn đơn vị tính (ví dụ: `Ly`), gán nhóm món.
  3. Bật cấu hình tùy chọn: Chọn các size có sẵn kèm phụ thu, chọn mức đường/đá cho phép và tích chọn danh sách các nhóm Topping đi kèm (ví dụ: Trân châu trắng, Trân châu đen, Pudding).
* **Then (Thì):**
  1. `catalog-service` lưu thông tin vào cơ sở dữ liệu `catalog_db` (PostgreSQL).
  2. Toàn bộ danh mục tùy chọn (Size, Đường, Đá, danh sách Topping liên kết) được đóng gói chuẩn hóa vào cột `options_config` định dạng **JSONB**.
  3. Cột `options_config` được đánh **GIN Index** trong PostgreSQL để phục vụ tra cứu containment/json path queries dưới 150ms.
  4. Đảm bảo phân lập Multi-tenant: Các ràng buộc `UNIQUE(tenant_id, category_code)` và `UNIQUE(tenant_id, product_code)` ngăn chặn trùng lặp mã trong cùng một quán nhưng cho phép tái sử dụng giữa các quán khác nhau.

---

## 2. Phân rã Công việc theo Jira Subtasks (Subtasks Breakdown)

Theo bảng phân công công việc từ Jira/Linear:

| Mã Task | Tên công việc (Subtask) | Phân hệ (Module) | Trọng tâm công nghệ |
| :---: | :--- | :---: | :--- |
| **Task #30** | Lập trình API CRUD Category & Product trong `catalog-service` | `catalog-service`, `api-gateway` | Java 21, Spring Boot 4.x, Spring Data JPA, MapStruct, OpenAPI Swagger, Gateway WebFlux Routing |
| **Task #31** | Cấu hình trường `options_config` dạng JSONB & tạo GIN Index trên PostgreSQL | `catalog-service`, `infra` | PostgreSQL 15, Flyway Migration, GIN Index, Hibernate 6 `@JdbcTypeCode(SqlTypes.JSON)` |
| **Task #32** | Dựng giao diện Quản lý Thực đơn & Topping/Đường đá trên Web Admin | Frontend (`admin-web`) | Next.js (App Router), Tailwind CSS / shadcn/ui, React Hook Form, Zod, Axios / Fetch Client |

---

## 3. Kiến trúc Luồng Dữ liệu & Sơ đồ Tổng thể

```
┌────────────────────────────────────────────────────────────────────────┐
│                        Web Admin (Next.js)                             │
│       - Trang Quản lý Thực đơn & Form cấu hình Topping / Options       │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │ HTTP Requests (Header: Authorization: Bearer <JWT>)
                                    ▼
┌────────────────────────────────────────────────────────────────────────┐
│                   API Gateway (Port 8080 - WebFlux)                    │
│   - Verify JWT & Header Enrichment: Trích xuất tenantId -> X-Tenant-Id │
│   - Route: /api/v1/categories/** -> catalog-service:8081               │
│   - Route: /api/v1/products/**   -> catalog-service:8081               │
│   - Global CORS & Rate Limiting                                        │
└───────────────────────────────────┬────────────────────────────────────┘
                                    │ Forwarded Internal HTTP (Header: X-Tenant-Id)
                                    ▼
┌────────────────────────────────────────────────────────────────────────┐
│                  Catalog Service (Port 8081 - MVC)                     │
│  ┌───────────────────────┐         ┌────────────────────────────────┐  │
│  │ CategoryController    │         │ ProductController              │  │
│  │ CategoryService       │         │ ProductService                 │  │
│  │ CategoryRepository    │         │ ProductRepository              │  │
│  └──────────┬────────────┘         └───────────────┬────────────────┘  │
└─────────────┼──────────────────────────────────────┼───────────────────┘
              │                                      │
              ▼                                      ▼
┌────────────────────────────────────────────────────────────────────────┐
│                    PostgreSQL (catalog_db - Port 5432)                 │
│  ┌─────────────────────────────────┐   ┌─────────────────────────────┐ │
│  │ TABLE categories                │   │ TABLE products              │ │
│  │ - id (UUID PK)                  │   │ - id (UUID PK)              │ │
│  │ - tenant_id (UUID)              │◄──┼─ category_id (UUID FK)      │ │
│  │ - category_code, category_name  │   │ - product_code, name, price │ │
│  │ - UNIQUE(tenant_id, cat_code)   │   │ - is_topping, status        │ │
│  └─────────────────────────────────┘   │ - options_config (JSONB)    │ │
│                                        │   └── GIN Index             │ │
│                                        │ - UNIQUE(tenant_id, p_code) │ │
│                                        └─────────────────────────────┘ │
└────────────────────────────────────────────────────────────────────────┘
```

---

## 4. Kế hoạch Triển khai Chi tiết theo từng Phase

```
┌────────────────────────────────────────────────────────────────────────────────┐
│ Phase 1: Nâng cấp Dependencies & Datasource Configuration                      │
│   ├── Bổ sung Spring Data JPA, PostgreSQL, Flyway, MapStruct vào build.gradle   │
│   └── Cấu hình application.yml kết nối catalog_db trong Docker PostgreSQL       │
└───────────────────────────────────────┬────────────────────────────────────────┘
                                        │
┌───────────────────────────────────────▼────────────────────────────────────────┐
│ Phase 2: Thiết kế Schema & GIN Index Database Migration (Task #31)             │
│   ├── Viết V1__init_catalog_schema.sql (categories, products)                  │
│   ├── Khởi tạo GIN Index trên options_config: USING gin (options_config)       │
│   └── Ràng buộc Multi-tenant Unique Constraints & B-Tree Indexes               │
└───────────────────────────────────────┬────────────────────────────────────────┘
                                        │
┌───────────────────────────────────────▼────────────────────────────────────────┐
│ Phase 3: Mô hình hóa DTOs, JSON Schema & Domain Entity                         │
│   ├── Schema JSON cho OptionsConfig (Size, Sugar, Ice, Toppings list)          │
│   ├── Entities: Category & Product mapping @JdbcTypeCode(SqlTypes.JSON)        │
│   └── DTOs Records (Create/Update/Response) với Jakarta Validation             │
└───────────────────────────────────────┬────────────────────────────────────────┘
                                        │
┌───────────────────────────────────────▼────────────────────────────────────────┐
│ Phase 4: Repositories & MapStruct Mappers                                      │
│   ├── CategoryRepository & ProductRepository (Multi-tenant Query Methods)      │
│   └── CategoryMapper & ProductMapper với ánh xạ JSONB                          │
└───────────────────────────────────────┬────────────────────────────────────────┘
                                        │
┌───────────────────────────────────────▼────────────────────────────────────────┐
│ Phase 5: Service Layer Business Logic (Task #30)                               │
│   ├── CategoryService: CRUD danh mục, kiểm tra không xóa khi còn sản phẩm      │
│   ├── ProductService: CRUD sản phẩm, validate Topping ID, đóng gói JSONB       │
│   └── Xử lý ngoại lệ chuẩn hóa (ResourceNotFoundException, Duplicate,...)       │
└───────────────────────────────────────┬────────────────────────────────────────┘
                                        │
┌───────────────────────────────────────▼────────────────────────────────────────┐
│ Phase 6: REST Controller Layer & OpenAPI Documentation                         │
│   ├── CategoryController & ProductController (Chuẩn ApiResponse envelope)    │
│   ├── Swagger Annotations (@Tag, @Operation, @ApiResponse, @Schema)            │
│   └── Cập nhật Route & CORS tại api-gateway (cho /api/v1/categories/**)        │
└───────────────────────────────────────┬────────────────────────────────────────┘
                                        │
┌───────────────────────────────────────▼────────────────────────────────────────┐
│ Phase 7: Kiểm thử Tự động & Hợp đồng API (Verification & Contract Testing)     │
│   ├── Unit tests (Mockito) cho CategoryService & ProductService                │
│   ├── Integration tests kiểm thử GIN Index & JSONB containment query           │
│   └── Cập nhật và kiểm chứng Spring Cloud Contract tests                       │
└───────────────────────────────────────┬────────────────────────────────────────┘
                                        │
┌───────────────────────────────────────▼────────────────────────────────────────┐
│ Phase 8: Đặc tả Giao diện Web Admin Next.js (Task #32)                         │
│   ├── Sơ đồ UI Component Form Quản lý Thực đơn & Topping Configurator          │
│   └── API Client Contract mẫu cho Frontend                                     │
└────────────────────────────────────────────────────────────────────────────────┘
```

---

### Phase 1: Nâng cấp Dependencies & Datasource Configuration

#### 1.1. Cập nhật `catalog-service/build.gradle`
Hiện tại `catalog-service` chỉ chứa Web MVC cơ bản và Spring Cloud Contract. Cần bổ sung đầy đủ bộ công cụ tương đương với `auth-service`:
* `org.springframework.boot:spring-boot-starter-data-jpa`
* `org.springframework.boot:spring-boot-starter-validation`
* `runtimeOnly 'org.postgresql:postgresql'`
* `org.springframework.boot:spring-boot-starter-flyway`
* `org.flywaydb:flyway-core`
* `org.flywaydb:flyway-database-postgresql`
* `org.mapstruct:mapstruct:1.6.0` và processors
* Jackson Datatype JSR310

#### 1.2. Cập nhật `catalog-service/src/main/resources/application.yml`
Cấu hình kết nối tới database `catalog_db` (đã được tạo sẵn trong `infra/init-databases.sql`):
```yaml
server:
  port: ${PORT:8081}

spring:
  application:
    name: catalog-service

  datasource:
    url: jdbc:postgresql://${DB_HOST:localhost}:${DB_PORT:5432}/${DB_NAME:catalog_db}
    username: ${DB_USER:postgres}
    password: ${DB_PASSWORD:secretpassword}
    driver-class-name: org.postgresql.Driver

  jpa:
    hibernate:
      ddl-auto: validate
    show-sql: true
    properties:
      hibernate:
        format_sql: true

  flyway:
    enabled: true
    locations: classpath:db/migration
    baseline-on-migrate: true

springdoc:
  api-docs:
    path: /v3/api-docs
    enabled: true
  swagger-ui:
    path: /swagger-ui.html
    enabled: true
    operations-sorter: method
    tags-sorter: alpha
```

---

### Phase 2: Thiết kế Schema & GIN Index Database Migration (Task #31)

Tạo file migration: `catalog-service/src/main/resources/db/migration/V1__init_catalog_schema.sql`.

#### 2.1. Cấu trúc Bảng `categories`
```sql
CREATE TABLE IF NOT EXISTS categories (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    category_code VARCHAR(30) NOT NULL,
    category_name VARCHAR(100) NOT NULL,
    description VARCHAR(255),
    display_order INT DEFAULT 0,
    status VARCHAR(30) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_category_tenant_code UNIQUE (tenant_id, category_code)
);

CREATE INDEX idx_categories_tenant ON categories (tenant_id);
```

#### 2.2. Cấu trúc Bảng `products` & Cấu hình GIN Index
```sql
CREATE TABLE IF NOT EXISTS products (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    category_id UUID NOT NULL,
    product_code VARCHAR(50) NOT NULL,
    product_name VARCHAR(150) NOT NULL,
    price DECIMAL(12, 2) NOT NULL,
    unit VARCHAR(30) NOT NULL,
    image_url VARCHAR(255),
    options_config JSONB NULL,
    is_topping BOOLEAN NOT NULL DEFAULT FALSE,
    status VARCHAR(30) NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_product_tenant_code UNIQUE (tenant_id, product_code),
    CONSTRAINT fk_product_category FOREIGN KEY (category_id) REFERENCES categories (id) ON DELETE RESTRICT
);

-- B-Tree Index tối ưu hóa nạp danh mục thực đơn theo gian hàng (<150ms)
CREATE INDEX idx_products_tenant_category ON products (tenant_id, category_id);
CREATE INDEX idx_products_tenant_status ON products (tenant_id, status);

-- GIN Index trên trường JSONB options_config phục vụ truy vấn và filter cấu hình tùy chọn
CREATE INDEX idx_products_options_config_gin ON products USING gin (options_config);
```

---

### Phase 3: Mô hình hóa DTOs, JSON Schema & Domain Entity

#### 3.1. Cấu trúc JSON Schema của `options_config`
Theo yêu cầu nghiệp vụ và tài liệu thiết kế, `options_config` lưu trữ cấu hình tùy chọn món bao gồm:
* `sizes`: Danh sách kích thước (Size M: +0đ, Size L: +10.000đ).
* `sugar_levels`: Danh sách mức đường cho phép (`["100%", "70%", "50%", "30%", "0%"]`, mặc định `100%`).
* `ice_levels`: Danh sách mức đá cho phép (`["100%", "70%", "50%", "0%"]`, mặc định `100%`).
* `toppings`: Danh sách Topping được phép bán kèm cho món này, chứa `topping_product_id` (trỏ đến sản phẩm có `is_topping = true`), tên Topping và đơn giá tại thời điểm gán.

**Ví dụ Payload JSONB thực tế của món "Trà sữa Tắc":**
```json
{
  "sizes": [
    { "code": "M", "name": "Size Vừa (M)", "extraPrice": 0.0, "isDefault": true },
    { "code": "L", "name": "Size Lớn (L)", "extraPrice": 8000.0, "isDefault": false }
  ],
  "sugarLevels": [
    { "level": "100%", "isDefault": true },
    { "level": "70%", "isDefault": false },
    { "level": "50%", "isDefault": false },
    { "level": "30%", "isDefault": false },
    { "level": "0%", "isDefault": false }
  ],
  "iceLevels": [
    { "level": "100%", "isDefault": true },
    { "level": "70%", "isDefault": false },
    { "level": "50%", "isDefault": false },
    { "level": "0%", "isDefault": false }
  ],
  "toppings": [
    {
      "toppingProductId": "a1b2c3d4-e5f6-7890-abcd-ef1234567890",
      "toppingCode": "TOP-TRAN-CHAU-DEN",
      "toppingName": "Trân châu đen",
      "price": 8000.0
    },
    {
      "toppingProductId": "b2c3d4e5-f6a7-8901-bcde-f23456789012",
      "toppingCode": "TOP-PUDDING-TRUNG",
      "toppingName": "Pudding Trứng",
      "price": 10000.0
    }
  ],
  "presetNotes": [
    "Không cay",
    "Không rau",
    "Không hành",
    "Nước trong",
    "Mang về"
  ],
  "allowCustomNote": true
}
```

#### 3.2. Java Model cho `OptionsConfig` (POJO / Records)
* `OptionsConfig.java`:
  ```java
  public record OptionsConfig(
      List<SizeOption> sizes,
      List<SugarOption> sugarLevels,
      List<IceOption> iceLevels,
      List<ToppingReference> toppings,
      List<String> presetNotes,
      boolean allowCustomNote
  ) {}
  ```
* `SizeOption(String code, String name, BigDecimal extraPrice, boolean isDefault)`
* `SugarOption(String level, boolean isDefault)`
* `IceOption(String level, boolean isDefault)`
* `ToppingReference(UUID toppingProductId, String toppingCode, String toppingName, BigDecimal price)`

#### 3.3. Entity Classes
* `Category.java`: Khóa chính `UUID id`, `UUID tenantId`, `categoryCode`, `categoryName`, `description`, `displayOrder`, `status`, `createdAt`, `updatedAt`.
* `Product.java`:
  ```java
  @Entity
  @Table(name = "products")
  @Data
  @Builder
  @NoArgsConstructor
  @AllArgsConstructor
  public class Product {
      @Id
      @GeneratedValue(strategy = GenerationType.UUID)
      private UUID id;

      @Column(name = "tenant_id", nullable = false)
      private UUID tenantId;

      @ManyToOne(fetch = FetchType.LAZY)
      @JoinColumn(name = "category_id", nullable = false)
      private Category category;

      @Column(name = "product_code", nullable = false, length = 50)
      private String productCode;

      @Column(name = "product_name", nullable = false, length = 150)
      private String productName;

      @Column(nullable = false, precision = 12, scale = 2)
      private BigDecimal price;

      @Column(nullable = false, length = 30)
      private String unit;

      @Column(name = "image_url")
      private String imageUrl;

      @JdbcTypeCode(SqlTypes.JSON)
      @Column(name = "options_config", columnDefinition = "jsonb")
      private OptionsConfig optionsConfig;

      @Column(name = "is_topping", nullable = false)
      private boolean isTopping;

      @Column(nullable = false, length = 30)
      private String status;

      @CreationTimestamp
      @Column(name = "created_at", updatable = false)
      private Instant createdAt;

      @UpdateTimestamp
      @Column(name = "updated_at")
      private Instant updatedAt;
  }
  ```

#### 3.4. DTOs Records
* **Category DTOs:**
  - `CreateCategoryRequest(categoryCode, categoryName, description, displayOrder)`
  - `UpdateCategoryRequest(categoryName, description, displayOrder, status)`
  - `CategoryResponse(id, tenantId, categoryCode, categoryName, description, displayOrder, status, createdAt)`
* **Product DTOs:**
  - `CreateProductRequest(categoryId, productCode, productName, price, unit, imageUrl, optionsConfig, isTopping)`
  - `UpdateProductRequest(categoryId, productName, price, unit, imageUrl, optionsConfig, isTopping, status)`
  - `ProductResponse(id, tenantId, categoryId, categoryName, productCode, productName, price, unit, imageUrl, optionsConfig, isTopping, status, createdAt)`
  - `ProductStatusUpdateRequest(status)`

---

### Phase 4: Repositories & MapStruct Mappers

#### 4.1. Repositories
* `CategoryRepository`:
  - `Optional<Category> findByIdAndTenantId(UUID id, UUID tenantId)`
  - `List<Category> findAllByTenantIdOrderByDisplayOrderAsc(UUID tenantId)`
  - `boolean existsByTenantIdAndCategoryCodeIgnoreCase(UUID tenantId, String categoryCode)`
* `ProductRepository`:
  - `Optional<Product> findByIdAndTenantId(UUID id, UUID tenantId)`
  - `List<Product> findAllByTenantId(UUID tenantId)`
  - `List<Product> findAllByTenantIdAndCategoryId(UUID tenantId, UUID categoryId)`
  - `List<Product> findAllByTenantIdAndIsToppingTrue(UUID tenantId)`
  - `boolean existsByTenantIdAndProductCodeIgnoreCase(UUID tenantId, String productCode)`
  - `long countByCategoryIdAndTenantId(UUID categoryId, UUID tenantId)`
  - Native Query với GIN Index / JSONB containment operator:
    ```java
    @Query(value = "SELECT * FROM products WHERE tenant_id = :tenantId AND options_config @> cast(:jsonCriteria as jsonb)", nativeQuery = true)
    List<Product> findProductsByOptionCriteria(@Param("tenantId") UUID tenantId, @Param("jsonCriteria") String jsonCriteria);
    ```

#### 4.2. Mappers
* `CategoryMapper`: Map `CreateCategoryRequest` $\rightarrow$ `Category`, `Category` $\rightarrow$ `CategoryResponse`.
* `ProductMapper`: Map `CreateProductRequest` $\rightarrow$ `Product`, `Product` $\rightarrow$ `ProductResponse`.

---

### Phase 5: Service Layer Business Logic (Task #30)

#### 5.1. `CategoryService`
* **`createCategory(UUID tenantId, CreateCategoryRequest req)`:**
  1. Kiểm tra mã danh mục không trùng trong gian hàng (`existsByTenantIdAndCategoryCodeIgnoreCase`). Nếu trùng $\rightarrow$ ném `DuplicateResourceException`.
  2. Tạo entity `Category`, gán `status = "ACTIVE"`.
  3. Lưu CSDL và trả về `CategoryResponse`.
* **`getCategories(UUID tenantId)`:** Lấy danh sách danh mục sắp xếp theo `displayOrder`.
* **`updateCategory(UUID tenantId, UUID categoryId, UpdateCategoryRequest req)`:** Kiểm tra tồn tại, cập nhật thông tin.
* **`deleteCategory(UUID tenantId, UUID categoryId)`:**
  1. Kiểm tra xem có sản phẩm nào đang thuộc danh mục này không (`countByCategoryIdAndTenantId > 0`).
  2. Nếu còn sản phẩm $\rightarrow$ ném `BadRequestException("Cannot delete category containing products. Reassign or delete products first")`.
  3. Xóa danh mục an toàn.

#### 5.2. `ProductService`
* **`createProduct(UUID tenantId, CreateProductRequest req)`:**
  1. Kiểm tra mã món không trùng trong tenant (`existsByTenantIdAndProductCodeIgnoreCase`).
  2. Kiểm tra `categoryId` tồn tại và thuộc `tenantId`.
  3. **Validate `optionsConfig`:**
     - Nếu có danh sách `toppings`, duyệt qua từng `toppingProductId` kiểm tra:
       - Món Topping phải tồn tại trong tenant.
       - Món Topping phải có cờ `isTopping = true` (không cho phép gán món ăn chính làm Topping).
  4. Lưu entity `Product`, bao gồm cột `optionsConfig` JSONB.
  5. Trả về `ProductResponse`.
* **`getProducts(UUID tenantId, UUID categoryId, Boolean isTopping, String status)`:** Lọc sản phẩm theo tiêu chí.
* **`getProductById(UUID tenantId, UUID productId)`:** Lấy chi tiết món kèm toàn bộ cấu hình tùy chọn.
* **`updateProduct(UUID tenantId, UUID productId, UpdateProductRequest req)`:** Cập nhật món và options.
* **`updateProductStatus(UUID tenantId, UUID productId, String status)`:** Cập nhật nhanh trạng thái (ACTIVE, OUT_OF_STOCK, INACTIVE) phục vụ nhân viên hoặc bếp.
* **`deleteProduct(UUID tenantId, UUID productId)`:** Xóa sản phẩm (hoặc chuyển trạng thái sang `INACTIVE` để bảo toàn lịch sử đơn hàng).

---

### Phase 6: REST Controller Layer & API Gateway Routing

#### 6.1. Cơ chế Xác thực & Truyền `X-Tenant-Id` (Gateway Header Enrichment)
* **Phía Client (Web Admin / Next.js):**
  - Client **chỉ cần gửi duy nhất** Token xác thực qua header:
    ```http
    Authorization: Bearer <JWT_TOKEN>
    ```
  - Client không cần phải tự bóc tách hay gắn thủ công `X-Tenant-Id` trong các lời gọi API.
* **Phía API Gateway (Port 8080):**
  - Gateway xác thực chữ ký (verify signature) và kiểm tra thời hạn của JWT một lần duy nhất tại cửa ngõ.
  - Gateway trích xuất `tenantId` và `role` từ Payload JWT, sau đó **làm giàu Header (Header Enrichment)** bằng cách tự động chèn header `X-Tenant-Id` vào request nội bộ rồi forward sang `catalog-service`:
    ```http
    X-Tenant-Id: <tenant_id_extracted_from_jwt>
    ```
* **Phía Catalog Service (Port 8081):**
  - Controller nhận trực tiếp `@RequestHeader("X-Tenant-Id") UUID tenantId` từ Gateway.
  - Lợi ích: `catalog-service` không phải tốn CPU giải mã JWT lần 2, độc lập với auth logic, và developer có thể test trực tiếp qua Swagger UI bằng cách nhập UUID quán.

#### 6.2. REST Endpoints Chuẩn hóa
Tất cả các API nhận `X-Tenant-Id` header (do Gateway forward) và bọc phản hồi trong `ApiResponse<T>`:

| Method | Đường dẫn API | Mô tả | Vai trò |
| :--- | :--- | :--- | :---: |
| `POST` | `/api/v1/categories` | Tạo mới danh mục món ăn | OWNER |
| `GET` | `/api/v1/categories` | Lấy danh sách danh mục của quán | OWNER / CASHIER |
| `GET` | `/api/v1/categories/{id}` | Lấy chi tiết danh mục | OWNER |
| `PUT` | `/api/v1/categories/{id}` | Cập nhật danh mục | OWNER |
| `DELETE` | `/api/v1/categories/{id}` | Xóa danh mục | OWNER |
| `POST` | `/api/v1/products` | Tạo món ăn / Topping kèm `options_config` | OWNER |
| `GET` | `/api/v1/products` | Lấy danh sách món ăn (hỗ trợ filter category/topping) | OWNER / CASHIER |
| `GET` | `/api/v1/products/{id}` | Lấy chi tiết món ăn & cấu hình tùy chọn | OWNER / CASHIER |
| `PUT` | `/api/v1/products/{id}` | Cập nhật thông tin món & `options_config` | OWNER |
| `PATCH` | `/api/v1/products/{id}/status` | Bật/tắt nhanh trạng thái món (ACTIVE/OUT_OF_STOCK) | OWNER / KITCHEN |
| `DELETE` | `/api/v1/products/{id}` | Xóa món ăn | OWNER |

#### 6.2. Cấu hình Gateway Route (`api-gateway`)
Cập nhật file `api-gateway/src/main/resources/application.yml` để định tuyến cả `/api/v1/categories/**` sang `catalog-service` (port 8081):
```yaml
            - id: catalog-service-api
              uri: http://localhost:8081
              predicates:
                - Path=/api/v1/products/**, /api/v1/categories/**
```

---

### Phase 7: Kiểm thử Tự động & Hợp đồng API (Verification & Testing)

1. **Unit Tests (Mockito):**
   - `CategoryServiceTest`:
     - Tạo danh mục thành công.
     - Trùng lặp `categoryCode` trong cùng tenant $\rightarrow$ ném `DuplicateResourceException`.
     - Hai tenant khác nhau cùng tạo `DM-TRASUA` $\rightarrow$ Cả hai đều thành công (Tenant Isolation).
     - Xóa danh mục khi còn sản phẩm $\rightarrow$ ném lỗi.
   - `ProductServiceTest`:
     - Tạo món "Trà sữa Tắc" kèm `optionsConfig` thành công.
     - Validate Topping không hợp lệ hoặc không phải `isTopping = true` $\rightarrow$ ném ngoại lệ.
     - Trùng mã món `productCode` $\rightarrow$ ném `DuplicateResourceException`.
2. **Integration Tests (PostgreSQL & GIN Index):**
   - Khởi chạy test lưu trữ và đọc dữ liệu `options_config` dạng JSONB.
   - Kiểm thử truy vấn tìm món có chứa Topping cụ thể qua GIN Index containment operator (`@>`).
3. **Contract Testing:**
   - Cập nhật Contract Test trong `src/contractTest` và kiểm chứng với `api-gateway` để toàn bộ test suite tiếp tục **BUILD SUCCESS**.

---

### Phase 8: Đặc tả Giao diện Web Admin Next.js (Task #32)

#### 8.1. Sơ đồ Cấu trúc Giao diện (`/admin/menu`)

```
┌──────────────────────────────────────────────────────────────────────────────────┐
│ QUẢN LÝ THỰC ĐƠN (Web Admin)                            [+ Thêm Nhóm] [+ Thêm Món]│
├────────────────────────────────┬─────────────────────────────────────────────────┤
│ NHÓM MÓN (Categories)          │ DANH SÁCH MÓN ĂN (Products)                     │
│ ────────────────────────────── │ ─────────────────────────────────────────────── │
│ • Tất cả (24)                  │ [🔍 Tìm kiếm món...] [Lọc theo nhóm ▼] [Trạng thái▼]│
│ • Trà sữa (8)                  │ ┌─────────────────────────────────────────────┐ │
│ • Cà phê (6)                   │ │ [Ảnh] Trà sữa Tắc                35.000đ    │ │
│ • Đá xay (4)                   │ │ Nhóm: Trà sữa | Size: M, L                  │ │
│ • Topping (6)                  │ │ Topping: Trân châu đen, Pudding             │ │
│                                │ │ Trạng thái: [ Đang bán ● ]   [Sửa] [Xóa]    │ │
│                                │ └─────────────────────────────────────────────┘ │
└────────────────────────────────┴─────────────────────────────────────────────────┘
```

#### 8.2. Modal "Thêm / Sửa Món ăn" & Topping Configurator
1. **Tab Thông tin cơ bản:**
   - Tên món (input): `Trà sữa Tắc`
   - Mã món (input): `SP-TRASUATAC`
   - Nhóm món (select dropdown): `Trà sữa`
   - Giá niêm yết (number): `35000`
   - Đơn vị tính (select): `Ly`
   - Cờ Topping (switch): `Không` (Nếu bật `Có` thì món này dùng làm Topping cho món khác).
2. **Tab Cấu hình Tùy chọn (Options Configurator):**
   - **Tùy chọn Size (Kích cỡ):**
     - Bật/tắt switch "Cho phép chọn Size".
     - Bảng kích cỡ: Thêm dòng Size (Mã size, Tên size, Giá cộng thêm, Mặc định).
   - **Tùy chọn Độ ngọt (Mức đường):**
     - Checkbox các mức: `100% (Mặc định)`, `70%`, `50%`, `30%`, `0%`.
   - **Tùy chọn Mức đá:**
     - Checkbox các mức: `100% (Mặc định)`, `70%`, `50%`, `0%`.
   - **Danh sách Topping đi kèm:**
     - Multi-select hiển thị danh sách các món Topping đã tạo (lọc `is_topping = true`).
     - Cho phép chọn nhiều: `Trân châu đen (+8k)`, `Pudding (+10k)`, `Thạch dừa (+6k)`.

#### 8.3. Đặc tả API Contract cho Frontend

* **Endpoint:** `POST http://localhost:8080/api/v1/products`
* **Headers:**
  - `Content-Type: application/json`
  - `Authorization: Bearer <jwt_token>` *(Client Next.js chỉ cần gửi JWT; API Gateway sẽ tự động verify và làm giàu header `X-Tenant-Id` chuyển tiếp xuống Backend)*
* **Request Body Mẫu:**
  ```json
  {
    "categoryId": "c0a80123-7c2b-4c71-a7a3-e857f2a35301",
    "productCode": "SP-TRASUATAC",
    "productName": "Trà sữa Tắc",
    "price": 35000.0,
    "unit": "Ly",
    "imageUrl": "https://cdn.example.com/images/tra-sua-tac.jpg",
    "isTopping": false,
    "optionsConfig": {
      "sizes": [
        { "code": "M", "name": "Size M", "extraPrice": 0.0, "isDefault": true },
        { "code": "L", "name": "Size L", "extraPrice": 8000.0, "isDefault": false }
      ],
      "sugarLevels": [
        { "level": "100%", "isDefault": true },
        { "level": "70%", "isDefault": false },
        { "level": "50%", "isDefault": false },
        { "level": "0%", "isDefault": false }
      ],
      "iceLevels": [
        { "level": "100%", "isDefault": true },
        { "level": "70%", "isDefault": false },
        { "level": "50%", "isDefault": false },
        { "level": "0%", "isDefault": false }
      ],
      "toppings": [
        {
          "toppingProductId": "d1e2f3a4-7c2b-4c71-a7a3-e857f2a35399",
          "toppingCode": "TOP-TRAN-CHAU-DEN",
          "toppingName": "Trân châu đen",
          "price": 8000.0
        }
      ]
    }
  }
  ```
* **Response Body Mẫu (Status 201 Created):**
  ```json
  {
    "success": true,
    "code": 201,
    "message": "Product created successfully",
    "data": {
      "id": "f5a6b7c8-7c2b-4c71-a7a3-e857f2a35344",
      "tenantId": "e27bb998-7c2b-4c71-a7a3-e857f2a35349",
      "categoryId": "c0a80123-7c2b-4c71-a7a3-e857f2a35301",
      "categoryName": "Trà sữa",
      "productCode": "SP-TRASUATAC",
      "productName": "Trà sữa Tắc",
      "price": 35000.0,
      "unit": "Ly",
      "imageUrl": "https://cdn.example.com/images/tra-sua-tac.jpg",
      "isTopping": false,
      "status": "ACTIVE",
      "optionsConfig": {
        "sizes": [
          { "code": "M", "name": "Size M", "extraPrice": 0.0, "isDefault": true },
          { "code": "L", "name": "Size L", "extraPrice": 8000.0, "isDefault": false }
        ],
        "sugarLevels": [
          { "level": "100%", "isDefault": true },
          { "level": "70%", "isDefault": false },
          { "level": "50%", "isDefault": false },
          { "level": "0%", "isDefault": false }
        ],
        "iceLevels": [
          { "level": "100%", "isDefault": true },
          { "level": "70%", "isDefault": false },
          { "level": "50%", "isDefault": false },
          { "level": "0%", "isDefault": false }
        ],
        "toppings": [
          {
            "toppingProductId": "d1e2f3a4-7c2b-4c71-a7a3-e857f2a35399",
            "toppingCode": "TOP-TRAN-CHAU-DEN",
            "toppingName": "Trân châu đen",
            "price": 8000.0
          }
        ]
      },
      "createdAt": "2026-10-11T00:30:00Z"
    },
    "timestamp": "2026-10-11T00:30:01Z"
  }
  ```

---

## 5. Tiêu chuẩn Hoàn thành (Definition of Done - DoD)

1. [x] **Database Migration:** Script `V1__init_catalog_schema.sql` chạy thành công qua Flyway trên `catalog_db`, tạo bảng `categories`, `products`, ràng buộc `UNIQUE(tenant_id, ...)` và chỉ mục `GIN Index` trên `options_config`.
2. [x] **Backend Services:** Đầy đủ CRUD API cho Category và Product trong `catalog-service`, mapping chuẩn `@JdbcTypeCode(SqlTypes.JSON)`.
3. [x] **Multi-tenant Isolation:** Đảm bảo toàn bộ câu truy vấn đọc/ghi đều lọc chặt chẽ theo `tenant_id`.
4. [x] **API Gateway:** Cấu hình định tuyến và CORS cho `/api/v1/categories/**` và `/api/v1/products/**` qua cổng 8080.
5. [x] **Automated Tests:** 100% Unit test cho Service Layer pass, integration test với JSONB/PostgreSQL thành công, Contract tests pass.
6. [x] **OpenAPI Specs:** Swagger UI tại `http://localhost:8080/swagger-ui.html` hiển thị đầy đủ schema và mô tả của Catalog Service.
7. [x] **Frontend Ready:** Cung cấp đầy đủ UI layout component và API contract JSON cho đội ngũ Web Admin (Next.js) thực hiện Task #32.
