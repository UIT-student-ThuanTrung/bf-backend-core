# Chi Tiết Mã Nguồn: `JwtTokenServiceImpl.java` (Auth Service)

> **Đường dẫn tệp:** [`auth-service/src/main/java/com/bf/auth/service/impl/JwtTokenServiceImpl.java`](file:///d:/bf-backend-core/auth-service/src/main/java/com/bf/auth/service/impl/JwtTokenServiceImpl.java)  
> **Module:** `auth-service`  
> **Thành phần:** Service Implementation (Nimbus JOSE / JWT)  
> **Vai trò:** Cấp phát và ký số mã thông báo truy cập JSON Web Token (JWT) theo thuật toán mã hóa bất đối xứng RS256. Đóng gói đầy đủ các claims nhận diện nhân viên (`sub`), vai trò (`role`) và mã định danh cửa hàng (`tenant_id`).

---

## 1. Khai Báo Lớp & Các Thuộc Tính (Lines 22 – 28)

```java
@Slf4j
@Service
@RequiredArgsConstructor
public class JwtTokenServiceImpl implements JwtTokenService {

    private final JwtProperties jwtProperties;
    private final RsaKeyProvider rsaKeyProvider;
```

### Giải thích chi tiết:
* `@Slf4j`: Cung cấp logger ghi nhận các sự kiện cấp phát token hoặc lỗi phát sinh trong quá trình ký số.
* `@Service`: Đánh dấu Service Bean trong tầng nghiệp vụ của Spring Boot.
* `@RequiredArgsConstructor`: Tự động tiêm các bean phụ thuộc `JwtProperties` và `RsaKeyProvider`.
* `JwtProperties`: Cung cấp cấu hình thời hạn hiệu lực của token (mặc định: 28.800 giây = 8 tiếng), tên Issuer (`bf-auth-service`), Key ID (`bf-auth-key-v1`).
* `RsaKeyProvider`: Cung cấp khóa bí mật `privateKey` để thực hiện ký số.

---

## 2. Hàm `generateStaffToken(User staff, UUID tenantId, Long customExpirationSeconds)` (Lines 31 – 69)

> **Mục đích:** Tạo ra chuỗi JWT chuẩn RFC 7519 được ký bằng Private Key RSA 2048-bit cho nhân viên đăng nhập vào ca làm việc.

```java
    @Override
    public String generateStaffToken(User staff, UUID tenantId, Long customExpirationSeconds) {
        try {
            Instant now = Instant.now();
            long expSeconds = (customExpirationSeconds != null && customExpirationSeconds > 0)
                    ? customExpirationSeconds
                    : jwtProperties.getExpirationSeconds();
            Instant expiresAt = now.plusSeconds(expSeconds);

            JWTClaimsSet claimsSet = new JWTClaimsSet.Builder()
                    .subject(staff.getId().toString())
                    .issuer(jwtProperties.getIssuer())
                    .issueTime(Date.from(now))
                    .expirationTime(Date.from(expiresAt))
                    .jwtID(UUID.randomUUID().toString())
                    .claim("tenant_id", tenantId.toString())
                    .claim("role", staff.getRoleCode())
                    .claim("username", staff.getUsername())
                    .claim("full_name", staff.getFullName())
                    .build();

            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                    .keyID(jwtProperties.getKeyId())
                    .type(JOSEObjectType.JWT)
                    .build();

            SignedJWT signedJWT = new SignedJWT(header, claimsSet);
            JWSSigner signer = new RSASSASigner(rsaKeyProvider.getPrivateKey());
            signedJWT.sign(signer);

            String token = signedJWT.serialize();
            log.info("Generated RS256 JWT for staff user '{}' (ID: {}), tenant '{}', expires in {}s",
                    staff.getUsername(), staff.getId(), tenantId, expSeconds);

            return token;
        } catch (Exception e) {
            log.error("Failed to generate RSA-256 JWT for user '{}': {}", staff.getUsername(), e.getMessage(), e);
            throw new IllegalStateException("Could not generate JWT authentication token", e);
        }
    }
```

### Giải thích từng dòng code:
1. `Instant now = Instant.now();`: Lấy mốc thời gian hiện tại theo chuẩn UTC.
2. `long expSeconds = ...`: Tính toán thời hạn sống của token. Ưu tiên thời gian tùy biến `customExpirationSeconds` nếu có, nếu không thì lấy giá trị mặc định từ cấu hình (8 tiếng).
3. `Instant expiresAt = now.plusSeconds(expSeconds);`: Xác định mốc thời gian hết hạn (`exp`).
4. `JWTClaimsSet.Builder()`: Khởi tạo bộ tạo Payload (các Claims của JWT):
   * `.subject(staff.getId().toString())`: Claim chuẩn **`sub`**, chứa ID người dùng dạng UUID.
   * `.issuer(jwtProperties.getIssuer())`: Claim chuẩn **`iss`**, định danh nơi phát hành token (`bf-auth-service`).
   * `.issueTime(Date.from(now))`: Claim chuẩn **`iat`**, thời điểm cấp phát token.
   * `.expirationTime(Date.from(expiresAt))`: Claim chuẩn **`exp`**, thời điểm hết hiệu lực.
   * `.jwtID(UUID.randomUUID().toString())`: Claim chuẩn **`jti`**, mã định danh ngẫu nhiên duy nhất của token (dùng để chống replay attack hoặc làm blacklist sau này).
   * `.claim("tenant_id", tenantId.toString())`: **Claim Multi-tenancy cốt lõi**: Gắn ID gian hàng vào token. Nhờ claim này, API Gateway sẽ bóc tách và phân lập dữ liệu đúng cho từng quán.
   * `.claim("role", staff.getRoleCode())`: Claim vai trò (`OWNER`, `CASHIER`, `KITCHEN`...).
   * `.claim("username", staff.getUsername())`: Tên đăng nhập.
   * `.claim("full_name", staff.getFullName())`: Tên hiển thị của nhân viên.
5. `JWSHeader.Builder(JWSAlgorithm.RS256)`: Khởi tạo Header của JWT:
   * Thuật toán: **RS256** (chữ ký số RSA với SHA-256).
   * `.keyID(jwtProperties.getKeyId())`: Đính kèm Key ID (ví dụ: `bf-auth-key-v1`) để bên nhận (API Gateway) biết tìm Public Key nào để verify.
   * `.type(JOSEObjectType.JWT)`: Loại đối tượng là `JWT`.
6. `SignedJWT signedJWT = new SignedJWT(header, claimsSet);`: Đóng gói Header và Payload thành đối tượng JWT chưa ký.
7. `JWSSigner signer = new RSASSASigner(rsaKeyProvider.getPrivateKey());`: Tạo bộ ký số RSA sử dụng Private Key của server.
8. `signedJWT.sign(signer);`: **Thực hiện phép ký toán học**:
   * Ghép `base64(header) + "." + base64(payload)`.
   * Băm bằng SHA-256, sau đó mã hóa bằng Private Key RSA để tạo thành chữ ký số (Signature).
9. `String token = signedJWT.serialize();`: Nối Header, Payload và Chữ ký số bằng dấu chấm `.` tạo thành chuỗi Token dạng `header.payload.signature`.
10. `return token;`: Trả về chuỗi JWT hoàn chỉnh cho client sử dụng.

---

## 3. Hàm `getExpirationSeconds()` (Lines 71 – 74)

```java
    @Override
    public long getExpirationSeconds() {
        return jwtProperties.getExpirationSeconds();
    }
```

### Giải thích:
* Cung cấp số giây hết hạn mặc định để DTO `StaffLoginResponse` trả về trường `expires_in` cho Frontend lưu vào LocalStorage/Cookie và thiết lập bộ đếm thời gian tự động logout hoặc refresh.
