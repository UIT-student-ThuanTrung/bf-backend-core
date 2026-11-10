# 🧪 Dịch Vụ Định Lượng & Công Thức Món (recipe-service)

> **Bổ sung US-42 ngày 07/11/2026:** owner `INGREDIENT` và yield sản xuất đã có
> trong V4; graph chặn vòng lặp/độ sâu quá 3, gồm các mốc hiệu lực tương lai.
> Inventory V7 quản lý mẻ thực tế/lô/FEFO và tiêu hao BTP qua ingress Order riêng.
> Không trừ lại RAW khi xuất BTP. Xem [as-built sản xuất](../../../bf-product-docs/analysis/as-built/semi-finished-production.md).
> UI và producer Order/Kitchen/outbox chưa có; chưa phải luồng POS/KDS E2E hoàn chỉnh.

> **Bổ sung 07/11/2026 — UC-07 A2:** API công thức Size đã hỗ trợ `optionPolicies`
> để ấn định lượng nguyên liệu nền theo tùy chọn, NO_CHANGE tường minh và snapshot
> cùng phiên bản (Flyway V3). Catalog cung cấp metadata nhóm để kiểm tra lựa chọn;
> thiếu mapping có cảnh báo, không ngầm giữ lượng chuẩn. Topping tính riêng.
> Xem [as-built hiện hành](../../../bf-product-docs/analysis/as-built/recipe-owner-versions.md)
> và [addendum 3.1](../../../bf-product-docs/analysis/approved/RECIPE-OPTIONS-ADDENDUM-v3.1.md).

> **Cập nhật UC-07 ngày 06/11/2026:** service đã bổ sung công thức theo Size
> (`PRODUCT_VARIANT`) và Topping (`OPTION_ITEM`) trong bảng `recipes`/`recipe_lines`,
> có phiên bản, hiệu lực và hao hụt. Xem tài liệu hiện hành
> [recipe-owner-versions](../../../bf-product-docs/analysis/as-built/recipe-owner-versions.md)
> để biết API publish/current/history và dự toán Size + Topping được chọn.
> Phần bên dưới mô tả **API/bảng legacy theo Product** còn được giữ cho consumer cũ.
> V2 không tự gán công thức cũ cho Size; chỉ chuyển khi có ánh xạ cụ thể.
> Bán thành phẩm P2 và Inventory ingress đã bổ sung ngày 07/11 như ghi chú trên;
> UI và producer Order/Kitchen/outbox chưa triển khai. Mapping lượng cuối đã có.
> API dự toán chỉ đọc, không trừ/giữ tồn kho.

> [!NOTE]
> **Cổng chạy cục bộ:** `inventory-service` mặc định dùng cổng `8086`; Recipe và API Gateway mặc định gọi `http://localhost:8086`. Adminer dùng cổng máy chủ `8085`, ánh xạ tới cổng `8080` trong container (`8085:8080`), nên hai dịch vụ không xung đột ở cấu hình mặc định. Nếu đổi `PORT` của Inventory, cần đặt `INVENTORY_SERVICE_URL` tương ứng cho Recipe và Gateway; không dùng cổng máy chủ đã được dịch vụ khác chiếm dụng. Các cổng mặc định này áp dụng khi chạy ứng dụng trực tiếp trên máy; nếu chạy trong container, URL phải dùng hostname và cổng có thể truy cập từ container gọi.


## 1. Giới Thiệu & Trách Nhiệm Nghiệp Vụ

**`recipe-service`** (hoạt động tại cổng `8084`) là microservice phụ trách quản lý **Công thức định lượng nguyên liệu thô** (BOM - Bill of Materials) cho từng món ăn, đồ uống trong nền tảng F&B SaaS đa khách thuê (`bf-backend-core`).

```
                              ┌─────────────────────────┐
                              │     API Gateway :8080   │
                              └────────────┬────────────┘
                                           │ /api/v1/recipes/**
                                           ▼
┌───────────────────────┐     ┌─────────────────────────┐     ┌─────────────────────────┐
│ catalog-service :8081 │◄────┤   recipe-service :8084  ├────►│ inventory-service :8086 │
│ (Xác thực món ăn)     │REST │   (Two-Phase Execution) │REST │ (Tra cứu UoM kho hàng)  │
└───────────────────────┘     └────────────┬────────────┘     └─────────────────────────┘
                                           │
                                           ▼
                              ┌─────────────────────────┐
                              │  PostgreSQL (recipe_db) │
                              │  product_recipes table  │
                              └─────────────────────────┘
```

### Trách Nhiệm Nghiệp Vụ Cốt Lõi:
1. **Thiết lập & Cập nhật Công thức Món (BOM Management):** Cho phép chủ quán (`OWNER`) hoặc quản lý kho (`STOREKEEPER`) cấu hình tỷ lệ định lượng nguyên liệu thô cần thiết để sản xuất 1 đơn vị thành phẩm bán ra (Ví dụ: 1 ly "Trà Sữa Ô Long" = `30g` Cốt Trà + `150ml` Sữa Tươi Tiệt Trùng).
2. **Quy chuẩn & Chuyển đổi Đơn vị Tính (`UnitConversionEngine`):** Hỗ trợ chuyển đổi linh hoạt giữa đơn vị công thức pha chế của bếp (ví dụ: `g`, `ml`, `thìa`) và đơn vị lưu kho chuẩn của thủ kho (ví dụ: `kg`, `lít`, `hộp`).
3. **Tính toán `conversionFactor` & Lượng Trừ Kho Dự Kiến:** Tự động tính hệ số quy đổi và tổng lượng nguyên liệu kho cần trừ khi bán $N$ phần món ăn (`GET /api/v1/recipes/products/{productId}/deductions?quantity=N`).
4. **Cập nhật Nguyên Tử Hai Pha (Two-Phase Atomic Execution Pattern):** Ngăn ngừa nghẽn kết nối cơ sở dữ liệu khi gọi liên dịch vụ qua REST, đồng thời đảm bảo công thức cũ không bao giờ bị mất nếu quá trình cập nhật công thức mới thất bại giữa chừng.
5. **Cô Lập Đa Khách Thuê Tuyệt Đối (Multi-tenancy Isolation):** Mọi công thức định lượng đều được gắn chặt với `tenant_id` của gian hàng, kết hợp Hibernate Filter tự động và kiểm tra tính hợp lệ của JWT claim, ngăn ngừa triệt để rò rỉ dữ liệu chéo gian hàng.

---

## 2. Công Nghệ & Hạ Tầng Kỹ Thuật

- **Ngôn ngữ & Runtime:** Java 21 (LTS), Gradle Multi-project.
- **Framework:** Spring Boot 4.1.1 (Spring Web MVC, Spring Data JPA, Spring Security OAuth2 Resource Server, Bean Validation).
- **Cơ sở dữ liệu:** PostgreSQL 15, Database riêng biệt: **`recipe_db`** (tuân thủ nguyên tắc *Database-per-Service*).
- **Migration Engine:** Flyway Migration ([`V1__init_product_recipes_schema.sql`](../../recipe-service/src/main/resources/db/migration/V1__init_product_recipes_schema.sql)).
- **Cổng dịch vụ (Port):** `8084`.
- **Tài liệu API:** SpringDoc OpenAPI 3.0 với Swagger UI tích hợp Bearer JWT SecurityScheme tại `/swagger-ui.html`.
- **Giao tiếp liên dịch vụ:** Spring 6 HTTP `RestClient` với `TenantHeaderInterceptor` tự động lan truyền header `X-Tenant-Id` và `X-Internal-Secret` để xác thực liên dịch vụ (Service-to-Service).
- **Bảo mật:** OAuth2 Resource Server xác thực chữ ký số RSA-256 JWT đồng bộ với `auth-service`.

---

## 3. Cấu Trúc Bảng Dữ Liệu & Ràng Buộc Cơ Sở Dữ Liệu

Toàn bộ dữ liệu công thức định lượng được lưu trữ trong bảng `product_recipes` thuộc schema `public` của cơ sở dữ liệu `recipe_db`:

```sql
CREATE TABLE IF NOT EXISTS product_recipes (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    selling_product_id UUID NOT NULL,
    raw_material_id UUID NOT NULL,
    quantity NUMERIC(15, 3) NOT NULL,
    unit VARCHAR(20) NOT NULL,
    conversion_factor NUMERIC(15, 4) NOT NULL DEFAULT 1.0000,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    
    CONSTRAINT uk_recipe_tenant_product_material UNIQUE (tenant_id, selling_product_id, raw_material_id)
);

CREATE INDEX idx_recipe_tenant_product ON product_recipes (tenant_id, selling_product_id);
```

### Ý Nghĩa Các Trường:
| Tên Cột | Kiểu Dữ Liệu | Ràng Buộc | Ý Nghĩa Nghiệp Vụ |
| :--- | :--- | :--- | :--- |
| `id` | `UUID` | `PRIMARY KEY` | Khóa chính ngẫu nhiên cho từng dòng nguyên liệu trong công thức |
| `tenant_id` | `UUID` | `NOT NULL` | Khóa định danh gian hàng (cô lập đa khách thuê) |
| `selling_product_id` | `UUID` | `NOT NULL` | ID món ăn bán ra (khớp với `id` trong `catalog-service`) |
| `raw_material_id` | `UUID` | `NOT NULL` | ID nguyên liệu thô (khớp với `id` trong `inventory-service`) |
| `quantity` | `NUMERIC(15, 3)` | `NOT NULL, > 0` | Định lượng tiêu hao cho 1 đơn vị món theo đơn vị bếp (`unit`) |
| `unit` | `VARCHAR(20)` | `NOT NULL` | Đơn vị định lượng của bếp (ví dụ: `g`, `ml`, `thìa`, `hộp`) |
| `conversion_factor` | `NUMERIC(15, 4)` | `NOT NULL, DEFAULT 1.0` | Hệ số quy đổi: $1 \text{ Đơn vị kho} = X \text{ Đơn vị bếp}$ |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | `NOT NULL` | Dấu thời gian kiểm toán (Auditing timestamps) |

> [!IMPORTANT]
> Ràng buộc duy nhất `uk_recipe_tenant_product_material` đảm bảo trong cùng một gian hàng (`tenant_id`), một món ăn (`selling_product_id`) **không bao giờ có thể chứa hai dòng định lượng trùng cùng một nguyên liệu thô** (`raw_material_id`).

---

## 4. Mô Hình Cập Nhật Hai Pha (Two-Phase Execution Pattern)

Để giải quyết triệt để rủi ro nghẽn Connection Pool cơ sở dữ liệu (`HikariCP`) khi gọi HTTP liên dịch vụ ra ngoài, cũng như bảo đảm tính nguyên tử (Atomicity) theo chuẩn ACID, `recipe-service` áp dụng mô hình **Two-Phase Atomic Execution**:

```mermaid
sequenceDiagram
    autonumber
    participant Client as Admin / Storekeeper
    participant Controller as RecipeController
    participant Service as RecipeServiceImpl
    participant Catalog as CatalogRestClient
    participant Inventory as InventoryRestClient
    participant Engine as UnitConversionEngine
    participant TxTemplate as TransactionTemplate (DB)

    Client->>Controller: POST /api/v1/recipes/products/{productId} (List of items)
    Controller->>Service: saveOrUpdateRecipe(command)
    
    rect rgba(255, 253, 240, 0.41)
        Note over Service,Engine: PHA 1: External Validations & Conversion (NGOÀI Transaction)
        Service->>Service: Kiểm tra trùng nguyên liệu trong payload (409 nếu trùng)
        Service->>Catalog: getProductByIdOrThrow(productId)
        Service->>Inventory: getRawMaterialByIdOrThrow(rawMaterialId) cho từng item
        Service->>Engine: calculateConversionFactor(stockUnit, recipeUnit, customFactor)
        Note over Service: Nếu Catalog/Inventory lỗi hoặc UoM không tương thích,<br/>ném ngoại lệ ngay lập tức. CSDL chưa hề bị mở kết nối!
    end

    rect rgba(255, 246, 240, 0.21)
        Note over Service,TxTemplate: PHA 2: Atomic Database Replacement (TRONG 1 Transaction duy nhất)
        Service->>TxTemplate: execute(status -> { ... })
        TxTemplate->>TxTemplate: deleteBySellingProductId(productId) [Xóa công thức cũ]
        TxTemplate->>TxTemplate: saveAll(entitiesToSave) [Lưu công thức mới]
        Note over TxTemplate: Toàn bộ quá trình xóa cũ và thêm mới cam kết nguyên tử.<br/>Nếu xảy ra lỗi, tự động Rollback 100%, bảo toàn công thức cũ!
    end

    Service-->>Controller: RecipeDetailDto
    Controller-->>Client: 200 OK (ApiResponse with RecipeDetailDto)
```

### Ưu Điểm Thiết Kế:
1. **Không mở giữ Database Transaction trong lúc gọi mạng:** Việc gọi HTTP ra `catalog-service` và `inventory-service` có thể mất từ 100ms đến vài giây nếu mạng chậm. Thực hiện Pha 1 hoàn toàn ngoài Transaction giúp Connection Pool của PostgreSQL không bị chiếm dụng vô ích, tăng khả năng chịu tải hàng nghìn RPS.
2. **Bảo toàn công thức cũ (Atomicity Guarantee):** Công thức cũ chỉ bị xóa trong Pha 2 khi tất cả các nguyên liệu ở Pha 1 đã được thẩm định hợp lệ 100%. Nếu có bất kỳ nguyên liệu nào không tồn tại hoặc lỗi mạng, hệ thống dừng lại ngay lập tức và CSDL không bị ảnh hưởng.

---

## 5. Kỹ thuật Quy Đổi Đơn Vị Đo Lường (`UnitConversionEngine`)

Hệ thống cung cấp [`DefaultUnitConversionEngine`](../../recipe-service/src/main/java/com/bf/recipe/uom/impl/DefaultUnitConversionEngine.java) hỗ trợ tính toán tự động giữa các đơn vị tính thông dụng trong ngành F&B:

| Nhóm Đo Lường (Group) | Đơn vị Lưu Kho Chuẩn | Các Đơn Vị Hỗ Trợ & Bí Danh (Aliases) | Hệ Số Quy Đổi Cơ Sở |
| :--- | :--- | :--- | :--- |
| **Khối lượng (MASS)** | `kg` (Kilogram) | `kg`, `g` (gam, gram), `mg` (miligram) | $1\text{ kg} = 1,000\text{ g} = 1,000,000\text{ mg}$ |
| **Thể tích (VOLUME)** | `l` (Lít) | `l` (lit, liter), `ml` (mililit), `cl` (centilit) | $1\text{ l} = 100\text{ cl} = 1,000\text{ ml}$ |
| **Số đếm rời (COUNT)** | `unit` (Đơn vị rời) | `cái`, `chiếc`, `hộp`, `gói`, `lon`, `chai`, `quả`, `trái`, `miếng`, `phần` | Quy đổi $1:1$ khi cùng đơn vị; hoặc qua `customFactor` |

### Công Thức Tính `conversionFactor` & Lượng Trừ Kho:
- **Hệ số quy đổi (`conversionFactor`):** Là số đơn vị công thức có trong 1 đơn vị kho:
  $$\text{conversionFactor} = \frac{\text{Giá trị cơ sở của đơn vị kho}}{\text{Giá trị cơ sở của đơn vị công thức}}$$
  *Ví dụ:* Kho lưu theo `kg` (giá trị cơ sở: `1.0`), công thức pha chế dùng `g` (giá trị cơ sở: `0.001`):
  $$\text{conversionFactor} = \frac{1.0}{0.001} = 1000.0$$
- **Lượng trừ kho tương đương (`stockEquivalentQuantity`):**
  $$\text{Lượng trừ kho} = \frac{\text{Định lượng công thức}}{\text{conversionFactor}}$$
  *Ví dụ:* Bán 1 ly trà sữa dùng $30\text{ g}$ cốt trà:
  $$\text{Lượng trừ kho} = \frac{30.0}{1000.0} = 0.030\text{ kg}$$

> [!WARNING]
> Nếu công thức định lượng khai báo đơn vị thuộc nhóm **Khối lượng** (`g`) nhưng nguyên liệu trong kho lưu theo nhóm **Thể tích** (`l`), hệ thống sẽ từ chối với lỗi **HTTP 422 Unprocessable Entity** (`IncompatibleUnitException`), tránh gây sai lệch dữ liệu kiểm kê kho.

---

## 6. Danh Sách REST APIs & Hướng Dẫn Sử Dụng

Mọi API đều được đặt dưới tiền tố `/api/v1/recipes` và trả về kết quả theo chuẩn **ApiResponse Envelope**:

```json
{
  "success": true,
  "code": 200,
  "message": "Thông điệp phản hồi",
  "data": { ... },
  "errors": null,
  "timestamp": "2026-10-19T22:30:00Z"
}
```

### Ma Trận Phân Quyền & Chi Tiết Endpoints:

| STT | Endpoint | HTTP Method | Quyền Hạn (RBAC) | Mô Tả Chức Năng |
| :---: | :--- | :---: | :--- | :--- |
| **1** | `/api/v1/recipes/products/{productId}` | `POST` | `ROLE_OWNER`, `ROLE_STOREKEEPER` | Thiết lập hoặc thay thế toàn bộ công thức cho món ăn |
| **2** | `/api/v1/recipes/products/{productId}` | `PUT` | `ROLE_OWNER`, `ROLE_STOREKEEPER` | Cập nhật thay thế công thức (Idempotent PUT) |
| **3** | `/api/v1/recipes/products/{productId}` | `GET` | `ROLE_OWNER`, `ROLE_STOREKEEPER`, `ROLE_KITCHEN` | Tra cứu chi tiết công thức định lượng của món ăn |
| **4** | `/api/v1/recipes/products/{productId}` | `DELETE` | **Chỉ `ROLE_OWNER`** | Xóa toàn bộ công thức định lượng của món |
| **5** | `/api/v1/recipes/products/{productId}/materials/{rawMaterialId}` | `DELETE` | `ROLE_OWNER`, `ROLE_STOREKEEPER` | Xóa một nguyên liệu thành phần khỏi công thức |
| **6** | `/api/v1/recipes/products/{productId}/deductions?quantity=N` | `GET` | `isAuthenticated()` (Thu ngân, POS) | Tính toán trước lượng nguyên liệu cần trừ kho khi bán N phần |

---

### Chi Tiết Request & Response Ví Dụ:

#### 1. Thiết lập công thức món (`POST /api/v1/recipes/products/{productId}`)
- **Headers:**
  - `Authorization: Bearer <JWT_TOKEN>`
  - `X-Tenant-Id: <TENANT_UUID>`
  - `Content-Type: application/json`
- **Request Body:**
  ```json
  {
    "items": [
      {
        "rawMaterialId": "e00a119b-acae-4928-ba3a-6b84c1189f01",
        "quantity": 30.0,
        "unit": "g",
        "customFactor": null
      },
      {
        "rawMaterialId": "e00a119b-acae-4928-ba3a-6b84c1189f02",
        "quantity": 150.0,
        "unit": "ml",
        "customFactor": null
      }
    ]
  }
  ```
- **Response Body (200 OK):**
  ```json
  {
    "success": true,
    "code": 200,
    "message": "Thiết lập công thức định lượng thành công",
    "data": {
      "sellingProductId": "c1387d7b-2e94-4d1a-9860-eecab100914a",
      "productCode": "TS-01",
      "productName": "Trà Sữa Trân Châu",
      "productUnit": "ly",
      "updatedAt": "2026-10-19T15:10:00Z",
      "items": [
        {
          "rawMaterialId": "e00a119b-acae-4928-ba3a-6b84c1189f01",
          "rawMaterialCode": "RM-01",
          "rawMaterialName": "Cốt Trà Đen",
          "recipeQuantity": 30.000,
          "recipeUnit": "g",
          "stockUnit": "kg",
          "conversionFactor": 1000.0000,
          "stockEquivalentQuantity": 0.0300
        },
        {
          "rawMaterialId": "e00a119b-acae-4928-ba3a-6b84c1189f02",
          "rawMaterialCode": "RM-02",
          "rawMaterialName": "Sữa Tươi Tiệt Trùng",
          "recipeQuantity": 150.000,
          "recipeUnit": "ml",
          "stockUnit": "l",
          "conversionFactor": 1000.0000,
          "stockEquivalentQuantity": 0.1500
        }
      ]
    },
    "errors": null,
    "timestamp": "2026-10-19T15:10:00Z"
  }
  ```

#### 2. Tính toán khấu trừ kho khi bán 3 ly (`GET /api/v1/recipes/products/{productId}/deductions?quantity=3.0`)
- **Response Body (200 OK):**
  ```json
  {
    "success": true,
    "code": 200,
    "message": "Tính toán lượng trừ kho thành công",
    "data": [
      {
        "rawMaterialId": "e00a119b-acae-4928-ba3a-6b84c1189f01",
        "rawMaterialName": "Cốt Trà Đen",
        "totalRecipeQuantity": 90.000,
        "recipeUnit": "g",
        "totalStockDeduction": 0.0900,
        "stockUnit": "kg"
      },
      {
        "rawMaterialId": "e00a119b-acae-4928-ba3a-6b84c1189f02",
        "rawMaterialName": "Sữa Tươi Tiệt Trùng",
        "totalRecipeQuantity": 450.000,
        "recipeUnit": "ml",
        "totalStockDeduction": 0.4500,
        "stockUnit": "l"
      }
    ],
    "errors": null,
    "timestamp": "2026-10-19T15:11:00Z"
  }
  ```

---

## 7. Xử Lý Ngoại Lệ & Mã Lỗi Chuẩn (Exception Handling)

Tất cả các ngoại lệ được bắt và xử lý tập trung tại [`GlobalExceptionHandler`](../../recipe-service/src/main/java/com/bf/recipe/exception/GlobalExceptionHandler.java) (kế thừa [`BaseGlobalExceptionHandler`](../../common-library/src/main/java/com/bf/common/exception/BaseGlobalExceptionHandler.java) từ `common-library`):

| Ngoại Lệ (Exception Class) | HTTP Status Code | Nguyên Nhân Phát Sinh |
| :--- | :---: | :--- |
| `MethodArgumentNotValidException` | `400 Bad Request` | Vi phạm Bean Validation (`@NotNull`, `@Positive`, `@NotBlank`) |
| `InvalidRecipeException` | `400 Bad Request` | Định lượng $\le 0$ hoặc mảng công thức rỗng |
| `ResourceNotFoundException` | `404 Not Found` | Món ăn chưa có công thức hoặc không tìm thấy trong Catalog/Inventory |
| `DuplicateRecipeItemException` | `409 Conflict` | Khai báo trùng lặp cùng một `rawMaterialId` trong một payload |
| `IncompatibleUnitException` | `422 Unprocessable Entity` | Đơn vị công thức khác nhóm đo lường với đơn vị kho (vd: `g` sang `l`) |
| `ServiceUnavailableException` | `503 Service Unavailable` | Dịch vụ Catalog hoặc Inventory phụ thuộc bị timeout hoặc mất kết nối mạng |
| `AccessDeniedException` | `403 Forbidden` | Người dùng không đủ quyền RBAC hoặc phát hiện giả mạo chéo tenant |

---

## 8. Chiến Lược Kiểm Thử (Testing Strategy)

Toàn bộ dịch vụ được bảo đảm chất lượng bởi **100 test cases tự động** đạt tỷ lệ pass **100%**:

```
recipe-service/src/test/java/com/bf/recipe/
├── client/
│   ├── CatalogRestClientTest.java          # Kiểm thử RestClient Catalog (MockRestServiceServer, 404, 503)
│   └── InventoryRestClientTest.java        # Kiểm thử RestClient Inventory (Timeout, ServiceUnavailable)
├── contract/
│   └── CatalogContractConsumerTest.java    # Khớp hợp đồng Groovy Stub với catalog-service
├── edgecase/
│   └── RecipeEdgeCasesTest.java            # 8 kịch bản biên (UoM sai, trùng lặp, số âm, số siêu nhỏ 0.005g)
├── integration/
│   └── RecipeEndToEndIntegrationTest.java  # E2E toàn trình, Rollback nguyên tử, Cô lập Tenant, Concurrency
├── multitenancy/
│   ├── TenantContextFilterTest.java        # Chống Cross-tenant Spoofing (403)
│   └── TenantEntityListenerTest.java       # Tự động gán tenant_id trước khi insert
├── repository/
│   └── ProductRecipeRepositoryTest.java    # Ràng buộc UNIQUE composite và Hibernate Tenant Filter
├── security/
│   ├── JwtRoleConverterTest.java           # Chuyển đổi RSA-256 JWT claim role sang GrantedAuthority
│   └── RecipeSecurityIntegrationTest.java  # Ma trận phân quyền RBAC (OWNER, STOREKEEPER, KITCHEN)
├── service/
│   └── RecipeServiceTest.java              # Nghiệp vụ Two-phase Atomic Execution
└── uom/
    └── DefaultUnitConversionEngineTest.java # Kiểm thử quy đổi Mass, Volume, Count, Custom factor
```

### Lệnh Chạy Kiểm Thử:
```powershell
# Chạy toàn bộ 100 tests của recipe-service
.\gradlew.bat :recipe-service:test

# Chạy riêng bộ kiểm thử tích hợp E2E
.\gradlew.bat :recipe-service:test --tests "com.bf.recipe.integration.*"

# Chạy riêng bộ kiểm thử trường hợp biên (Edge Cases)
.\gradlew.bat :recipe-service:test --tests "com.bf.recipe.edgecase.*"

# Chạy kiểm thử hợp đồng dữ liệu liên dịch vụ (Contract Test)
.\gradlew.bat :recipe-service:test --tests "com.bf.recipe.contract.*"
```

---

## 9. Cấu Hình Môi Trường & Swagger UI

### 9.1. Biến Môi Trường (`application.yml`):
```yaml
server:
  port: ${PORT:8084}

spring:
  datasource:
    url: ${DB_URL:jdbc:postgresql://localhost:5432/recipe_db}
    username: ${DB_USER:postgres}
    password: ${DB_PASSWORD:secretpassword}

services:
  catalog:
    url: ${CATALOG_SERVICE_URL:http://localhost:8081}
  inventory:
    url: ${INVENTORY_SERVICE_URL:http://localhost:8086}
  client:
    connect-timeout-ms: ${CLIENT_CONNECT_TIMEOUT_MS:2000}
    read-timeout-ms: ${CLIENT_READ_TIMEOUT_MS:3000}
```

### 9.2. Trải Nghiệm Thử Nghiệm API Trên Swagger UI:
- **Truy cập trực tiếp:** [http://localhost:8084/swagger-ui.html](http://localhost:8084/swagger-ui.html)
- **Truy cập qua API Gateway:** [http://localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html) (chọn `recipe-service` từ menu dropdown).
- **Xác thực:** Nhấn nút **Authorize** màu xanh lá ở góc phải màn hình và dán token Bearer JWT lấy từ `auth-service` (ví dụ: tài khoản có vai trò `OWNER` hoặc `STOREKEEPER`).
