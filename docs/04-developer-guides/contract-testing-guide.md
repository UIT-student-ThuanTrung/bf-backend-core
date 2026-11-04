# 🤝 Hướng Dẫn Kiểm Thử Hợp Đồng (Consumer-Driven Contract Testing)

## 1. Tại Sao Dự Án Sử Dụng Contract Testing?

Trong kiến trúc microservices:
- **Vấn đề truyền thống:** Khi Service A (`api-gateway`) gọi sang Service B (`catalog-service`), cách duy nhất để kiểm tra tính tương thích trước đây là khởi chạy toàn bộ các service và database lên cùng lúc (End-to-End Test). Điều này khiến quy trình build rất chậm, tốn tài nguyên và dễ thất bại do môi trường mạng không ổn định.
- **Giải pháp với Spring Cloud Contract:**
  - Bên cung cấp API (**Provider** - ví dụ `catalog-service`) viết ra một bản hợp đồng cam kết API (Contract).
  - Plugin tự động sinh ra một file **Stubs JAR** chứa các mock HTTP (WireMock).
  - Bên tiêu thụ (**Consumer** - ví dụ `api-gateway`) chỉ cần nạp file Stub này để chạy Integration Test. Quá trình kiểm thử diễn ra hoàn toàn cô lập, tốc độ mili-giây, không cần mở database hay chạy server thật.

---

## 2. Sơ Đồ Quy Trình Hoạt Động Của Hợp Đồng

```mermaid
sequenceDiagram
    participant Provider as Provider (catalog-service)
    participant LocalRepo as Kho Cục Bộ (~/.m2)
    participant Consumer as Consumer (api-gateway)

    Note over Provider: BƯỚC 1: XÁC LẬP & KIỂM CHỨNG HỢP ĐỒNG
    Provider ->> Provider: Viết file find_product_by_id.groovy
    Provider ->> Provider: ./gradlew :catalog-service:contractTest
    Provider ->> Provider: Đóng gói verifierStubsJar
    Provider ->> LocalRepo: publishToMavenLocal (catalog-service-stubs.jar)

    Note over Consumer, LocalRepo: BƯỚC 2: TIÊU THỤ STUB ĐỂ TEST TỰ ĐỘNG
    Consumer ->> LocalRepo: Tải catalog-service-stubs.jar
    Consumer ->> Consumer: Stub Runner tự khởi động WireMock tại port 8081
    Consumer ->> Consumer: WebTestClient gửi request qua Gateway
    Consumer ->> Consumer: Gateway forward sang WireMock (8081) & nhận kết quả đúng hợp đồng
```

---

## 3. Phía Provider (`catalog-service`)

### 3.1. Định nghĩa file hợp đồng
Hợp đồng được viết bằng Groovy DSL đặt tại [`catalog-service/src/contractTest/resources/contracts/catalog/find_product_by_id.groovy`](../../catalog-service/src/contractTest/resources/contracts/catalog/find_product_by_id.groovy):

```groovy
import org.springframework.cloud.contract.spec.Contract

Contract.make {
    description "should return product details when product exists by ID"
    request {
        method GET()
        url "/api/v1/products/1"
    }
    response {
        status OK()
        headers {
            contentType(applicationJson())
        }
        body([
            id: 1,
            name: "Special Pho Bo",
            price: 65000.0,
            status: "AVAILABLE",
            description: "Traditional Vietnamese beef noodle soup"
        ])
    }
}
```

### 3.2. Cấu hình lớp Base Test
Để kiểm chứng controller của Provider thực sự tuân thủ hợp đồng trên, lớp [`BaseContractTest.java`](../../catalog-service/src/contractTest/java/com/bf/catalog/BaseContractTest.java) được khởi tạo:

```java
@SpringBootTest
public abstract class BaseContractTest {

    @Autowired
    private ProductController productController;

    @BeforeEach
    public void setup() {
        RestAssuredMockMvc.standaloneSetup(productController);
    }
}
```

---

## 4. Phía Các Dịch Vụ Tiêu Thụ (Consumers)

### 4.1. Consumer 1: `api-gateway`
Phía `api-gateway` tích hợp thư viện `spring-cloud-starter-contract-stub-runner` và viết test tích hợp tại [`CatalogGatewayContractIntegrationTest.java`](../../api-gateway/src/test/java/com/bf/gateway/CatalogGatewayContractIntegrationTest.java):

```java
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureStubRunner(
        ids = "com.bf:catalog-service:+:stubs:8081",
        stubsMode = StubRunnerProperties.StubsMode.LOCAL
)
class CatalogGatewayContractIntegrationTest {

    @Autowired
    private WebTestClient webTestClient;

    @Test
    void shouldRouteCatalogRequestToStub() {
        webTestClient.get()
                .uri("/api/v1/products/1")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.id").isEqualTo(1)
                .jsonPath("$.name").isEqualTo("Special Pho Bo");
    }
}
```

### 4.2. Consumer 2: `recipe-service`
Trong luồng định lượng công thức BOM, `recipe-service` phải gọi sang `catalog-service` để kiểm tra sự tồn tại của món ăn (`productId`).
Dịch vụ kiểm thử sự tương thích hợp đồng tại [`CatalogContractConsumerTest.java`](../../recipe-service/src/test/java/com/bf/recipe/contract/CatalogContractConsumerTest.java) bằng `MockRestServiceServer` mô phỏng chính xác payload contract của Provider (`find_product_by_id.groovy`), xác thực các trường `id`, `name`, `price`, `status`:

```java
@Test
@DisplayName("Khớp hợp đồng Consumer-Producer với catalog-service (find_product_by_id)")
void shouldMatchCatalogContractSpecification() {
    UUID productId = UUID.fromString("c1387d7b-2e94-4d1a-9860-eecab100914a");
    // Nạp contract response khớp chính xác với find_product_by_id.groovy...
    Optional<ProductDto> resultOpt = catalogRestClient.findProductById(productId);
    assertThat(resultOpt).isPresent();
    assertThat(resultOpt.get().name()).isEqualTo("Special Pho Bo");
}
```

---

## 5. Tự Động Hóa Trong Gradle Build

Để nhà phát triển không phải gõ thủ công nhiều lệnh xuất bản stub, file [`api-gateway/build.gradle`](../../api-gateway/build.gradle#L11-L13) đã được cấu hình ràng buộc phụ thuộc tác vụ:

```groovy
tasks.named('test') {
    dependsOn ':catalog-service:publishToMavenLocal'
}
```

**Kết quả:** Mỗi khi bạn chạy `./gradlew test` hoặc `./gradlew :api-gateway:test`:
1. Gradle tự động chạy task publish stub của `catalog-service` lên kho cục bộ trước.
2. Sau đó mới chạy test của `api-gateway`.
3. Đảm bảo contract stub luôn luôn đồng bộ mới nhất với mã nguồn của Provider!

