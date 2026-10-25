# Chi Tiết Mã Nguồn: `RsaKeyProvider.java` (Auth Service)

> **Đường dẫn tệp:** [`auth-service/src/main/java/com/bf/auth/config/RsaKeyProvider.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/config/RsaKeyProvider.java)  
> **Module:** `auth-service`  
> **Thành phần:** Cryptographic Component (Nimbus JOSE / Java Security)  
> **Vai trò:** Quản lý vòng đời cặp khóa mật mã bất đối xứng RSA 2048-bit. Tải Private Key (chuẩn PKCS#8) để ký số JWT và Public Key (chuẩn X.509) để xuất bản JWK Set (`/.well-known/jwks.json`) cho API Gateway.

---

## 1. Khai Báo Lớp & Các Thuộc Tính (Lines 26 – 45)

```java
@Slf4j
@Component
@RequiredArgsConstructor
public class RsaKeyProvider {

    private final JwtProperties jwtProperties;
    private final ResourceLoader resourceLoader;

    @Getter
    private RSAPrivateKey privateKey;

    @Getter
    private RSAPublicKey publicKey;

    @Getter
    private RSAKey rsaKey;

    @Getter
    private JWKSet jwkSet;
```

### Giải thích chi tiết:
* `@Slf4j`: Ghi log thông báo quá trình nạp khóa thành công hoặc thất bại.
* `@Component`: Đăng ký thành phần quản lý khóa là Spring Bean đơn bản (Singleton).
* `JwtProperties jwtProperties`: Chứa cấu hình đường dẫn file `.pem`, mã Key ID (`kid`) và tên Issuer (`bf-auth-service`).
* `ResourceLoader resourceLoader`: Tiện ích của Spring dùng để nạp file từ classpath (thư mục `src/main/resources/certs/`).
* `RSAPrivateKey privateKey`: Khóa bí mật chỉ lưu tại `auth-service`, dùng để tạo chữ ký số RS256. Tuyệt đối không chia sẻ ra ngoài.
* `RSAPublicKey publicKey`: Khóa công khai dùng để kiểm tra chữ ký.
* `RSAKey rsaKey`: Đối tượng biểu diễn khóa RSA theo đặc tả chuẩn RFC 7517 (JSON Web Key - JWK).
* `JWKSet jwkSet`: Tập hợp các khóa công khai (`JWKSet`) phục vụ endpoint `/.well-known/jwks.json`.

---

## 2. Hàm `init()` (Lines 47 – 66)

> **Mục đích:** Tự động kích hoạt ngay sau khi Spring khởi tạo Bean (`@PostConstruct`), đọc file chứng chỉ, khởi tạo cặp khóa RSA và dựng sẵn tập khóa công khai JWK Set.

```java
    @PostConstruct
    public void init() {
        try {
            log.info("Initializing RSA Key Pair for JWT RS256 signing (Key ID: {})", jwtProperties.getKeyId());
            this.privateKey = loadPrivateKey();
            this.publicKey = loadPublicKey();

            this.rsaKey = new RSAKey.Builder(this.publicKey)
                    .privateKey(this.privateKey)
                    .keyID(jwtProperties.getKeyId())
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.RS256)
                    .build();

            this.jwkSet = new JWKSet(this.rsaKey.toPublicJWK());
            log.info("RSA Key Pair and JWK Set initialized successfully");
        } catch (Exception e) {
            log.error("Failed to initialize RSA key pair: {}", e.getMessage(), e);
            throw new IllegalStateException("Could not initialize RSA Key Pair for JWT signing", e);
        }
    }
```

### Giải thích từng dòng code:
1. `@PostConstruct`: Đảm bảo hàm này được chạy tự động 1 lần duy nhất lúc ứng dụng vừa khởi động, trước khi bất kỳ request nào được tiếp nhận.
2. `this.privateKey = loadPrivateKey();`: Tải khóa bí mật từ file `private_key.pem`.
3. `this.publicKey = loadPublicKey();`: Tải khóa công khai từ file `public_key.pem`.
4. `new RSAKey.Builder(this.publicKey)...`: Xây dựng đối tượng JWK:
   * `.privateKey(this.privateKey)`: Gắn kèm khóa bí mật.
   * `.keyID(jwtProperties.getKeyId())`: Đặt mã định danh khóa (ví dụ: `bf-auth-key-v1`). Giá trị này sẽ xuất hiện trong Header `kid` của JWT để Gateway biết cần dùng khóa nào để giải mã.
   * `.keyUse(KeyUse.SIGNATURE)`: Khai báo mục đích sử dụng khóa là **Ký số (Signature)**.
   * `.algorithm(JWSAlgorithm.RS256)`: Thuật toán mã hóa là **RS256** (RSA Signature với hàm băm SHA-256).
5. `this.jwkSet = new JWKSet(this.rsaKey.toPublicJWK());`:
   * **Chỉ xuất bản phần Public:** Hàm `toPublicJWK()` tước bỏ hoàn toàn thông tin Private Key, chỉ giữ lại Public Modulus (`n`) và Exponent (`e`).
   * Đóng gói vào đối tượng `JWKSet` để phục vụ API JWKS cho API Gateway truy vấn.
6. `catch (Exception e)`: Nếu file khóa bị thiếu hoặc sai định dạng, ghi log lỗi nghiêm trọng và ném ngoại lệ dừng ứng dụng (Fail-fast principle).

---

## 3. Hàm `loadPrivateKey()` (Lines 68 – 88)

> **Mục đích:** Đọc file chứng chỉ PEM, làm sạch các dòng tiêu đề và giải mã định dạng chuẩn **PKCS#8** thành đối tượng `RSAPrivateKey`.

```java
    private RSAPrivateKey loadPrivateKey() throws Exception {
        String keyContent;
        if (StringUtils.hasText(jwtProperties.getPrivateKeyPem())) {
            keyContent = jwtProperties.getPrivateKeyPem();
        } else {
            Resource resource = resourceLoader.getResource(jwtProperties.getPrivateKeyPath());
            try (InputStream is = resource.getInputStream()) {
                keyContent = StreamUtils.copyToString(is, StandardCharsets.UTF_8);
            }
        }

        String cleanedKey = keyContent
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s+", "");

        byte[] keyBytes = Base64.getDecoder().decode(cleanedKey);
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(keyBytes);
        KeyFactory keyFactory = KeyFactory.getInstance("RSA");
        return (RSAPrivateKey) keyFactory.generatePrivate(spec);
    }
```

### Giải thích từng dòng code:
1. `if (StringUtils.hasText(jwtProperties.getPrivateKeyPem()))`: Ưu tiên đọc chuỗi PEM truyền trực tiếp từ biến môi trường (nếu có, dùng cho production).
2. `else { ... }`: Nếu không có biến môi trường, dùng `resourceLoader` đọc file chứng chỉ từ thư mục `resources/certs/private_key.pem`.
3. `String cleanedKey = keyContent.replace(...).replaceAll("\\s+", "");`:
   * Cắt bỏ dòng tiêu đề `-----BEGIN PRIVATE KEY-----` và `-----END PRIVATE KEY-----`.
   * Xóa bỏ toàn bộ ký tự xuống dòng, khoảng trắng `\s+` để thu được chuỗi Base64 liên tục.
4. `byte[] keyBytes = Base64.getDecoder().decode(cleanedKey);`: Giải mã chuỗi Base64 thành mảng byte nhị phân ASN.1.
5. `PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(keyBytes);`: Đóng gói byte vào đặc tả khóa **PKCS#8** (tiêu chuẩn chuẩn hóa cho Private Key trong hệ sinh thái Java).
6. `KeyFactory keyFactory = KeyFactory.getInstance("RSA");`: Khởi tạo bộ tạo khóa RSA của Java Cryptography Architecture (JCA).
7. `return (RSAPrivateKey) keyFactory.generatePrivate(spec);`: Tạo và trả về đối tượng `RSAPrivateKey` sẵn sàng cho việc ký số.

---

## 4. Hàm `loadPublicKey()` (Lines 90 – 111)

> **Mục đích:** Đọc file chứng chỉ PEM, làm sạch và giải mã định dạng chuẩn **X.509** thành đối tượng `RSAPublicKey`.

```java
    private RSAPublicKey loadPublicKey() throws Exception {
        String keyContent;
        if (StringUtils.hasText(jwtProperties.getPublicKeyPem())) {
            keyContent = jwtProperties.getPublicKeyPem();
        } else {
            Resource resource = resourceLoader.getResource(jwtProperties.getPublicKeyPath());
            try (InputStream is = resource.getInputStream()) {
                keyContent = StreamUtils.copyToString(is, StandardCharsets.UTF_8);
            }
        }

        String cleanedKey = keyContent
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s+", "");

        byte[] keyBytes = Base64.getDecoder().decode(cleanedKey);
        X509EncodedKeySpec spec = new X509EncodedKeySpec(keyBytes);
        KeyFactory keyFactory = KeyFactory.getInstance("RSA");
        return (RSAPublicKey) keyFactory.generatePublic(spec);
    }
```

### Giải thích từng dòng code:
1. Tương tự như `loadPrivateKey`, hàm hỗ trợ đọc từ chuỗi PEM hoặc file `public_key.pem`.
2. `cleanedKey`: Loại bỏ header `-----BEGIN PUBLIC KEY-----` và `-----END PUBLIC KEY-----`.
3. `X509EncodedKeySpec spec = new X509EncodedKeySpec(keyBytes);`:
   * **Chuẩn X.509 (SubjectPublicKeyInfo):** Đối với Public Key, định dạng chuẩn quốc tế là X.509.
4. `return (RSAPublicKey) keyFactory.generatePublic(spec);`: Chuyển đổi đặc tả X.509 thành đối tượng `RSAPublicKey` phục vụ việc kiểm tra chữ ký và xuất bản JWKS.
