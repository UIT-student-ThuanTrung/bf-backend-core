# 🍲 Dịch Vụ Thực Đơn & Món Ăn (catalog-service)

## 1. Giới Thiệu & Trách Nhiệm Nghiệp Vụ

**`catalog-service`** (chạy tại cổng `8081`) chịu trách nhiệm quản lý danh mục sản phẩm, món ăn, giá bán và tình trạng sẵn sàng phục vụ trong hệ thống F&B.

Trong giai đoạn kiến trúc hiện tại, ngoài nhiệm vụ nghiệp vụ món ăn, `catalog-service` đóng vai trò là **Provider kiểu mẫu trong cơ chế Consumer-Driven Contract Testing** (Kiểm thử hợp đồng tự động giữa Gateway và Backend).

---

## 2. Công Nghệ & Trạng Thái Triển Khai Hiện Tại

- **Web & Framework:** `spring-boot-starter-web` (Spring MVC).
- **Tài liệu API:** `springdoc-openapi-starter-webmvc-ui` (v2.8.5).
- **Contract Testing:** Plugin Gradle `org.springframework.cloud.contract` (v4.2.0).
- **Trạng thái Dữ liệu:** 
  - *Hiện tại:* Đang sử dụng In-memory Mock Repository (`ConcurrentHashMap`) bên trong [`ProductService.java`](../../catalog-service/src/main/java/com/bf/catalog/service/ProductService.java).
  - *Kế hoạch:* Sẽ kết nối cơ sở dữ liệu `catalog_db` (PostgreSQL) thông qua Spring Data JPA và Flyway Migration.

---

## 3. Đặc Tả API Endpoints

> Xem contract tại `bf-product-docs/contracts/openapi/`.

- **Mã nguồn Controller:** [`ProductController.java`](../../catalog-service/src/main/java/com/bf/catalog/controller/ProductController.java)
- **Cấu hình CORS:** [`WebMvcCorsConfig.java`](../../catalog-service/src/main/java/com/bf/catalog/config/WebMvcCorsConfig.java)
- **DTO phản hồi:** [`ProductResponse.java`](../../catalog-service/src/main/java/com/bf/catalog/dto/response/ProductResponse.java)

---

## 4. Vai Trò Provider Trong Spring Cloud Contract Testing

Để đảm bảo API Gateway và các service tiêu thụ (Consumers — gồm `api-gateway` và `recipe-service`) không bị lỗi tích hợp khi gọi `catalog-service`, dịch vụ thiết lập hợp đồng tự động:

1. **Hợp đồng Groovy:** Định nghĩa tại [`find_product_by_id.groovy`](../../catalog-service/src/contractTest/resources/contracts/catalog/find_product_by_id.groovy):
   - Khi request `GET /api/v1/products/1` gửi đến, response bắt buộc phải trả về `HTTP 200`, `Content-Type: application/json` và các trường `id`, `name`, `price`, `status`, `description` đúng định dạng.
2. **Lớp Base Test:** [`BaseContractTest.java`](../../catalog-service/src/contractTest/java/com/bf/catalog/BaseContractTest.java) cấu hình `RestAssuredMockMvc.standaloneSetup(productController)` để chạy test tự động sinh ra mà không cần khởi động HTTP server thật.
3. **Đóng gói Stubs:** Task Gradle `:catalog-service:verifierStubsJar` tự động đóng gói file `catalog-service-0.0.1-SNAPSHOT-stubs.jar` (chứa WireMock mapping) để các consumer tải về kiểm thử độc lập.


---

## 5. Lộ Trình Mở Rộng Nghiệp Vụ (Production Roadmap)

Khi bước vào giai đoạn hoàn thiện nghiệp vụ F&B, `catalog-service` sẽ được bổ sung:
1. Kết nối PostgreSQL database `catalog_db` với lược đồ bảng `categories`, `products`, `product_variants` (size, topping).
2. Thêm trường `tenant_id` trên mọi bảng để phân tách thực đơn riêng cho từng cửa hàng theo mô hình Multi-tenant.
3. Tích hợp quản lý trạng thái món theo thời gian thực (ví dụ: Tạm hết hàng - OUT_OF_STOCK) để thông báo cho Web POS và KDS.

