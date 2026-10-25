# Chi Tiết Mã Nguồn: `TenantContextFilter.java` & `TenantContextHolder.java`

> **Đường dẫn tệp:**
> * [`common-library/src/main/java/com/bf/common/multitenancy/TenantContextFilter.java`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/multitenancy/TenantContextFilter.java)
> * [`common-library/src/main/java/com/bf/common/multitenancy/TenantContextHolder.java`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/multitenancy/TenantContextHolder.java)  
> **Module:** `common-library`  
> **Thành phần:** Multi-Tenancy Context & Servlet Filter  
> **Vai trò:** Cốt lõi của kiến trúc phân lập đa gian hàng (Multi-tenancy Data Isolation). Đọc header sạch `X-Tenant-Id` từ API Gateway, lưu trữ vào biến cục bộ theo từng luồng xử lý (`ThreadLocal`), cung cấp cho các tầng bên dưới truy cập và đảm bảo xóa sạch dữ liệu sau mỗi request.

---

## PHẦN A: `TenantContextFilter.java`

### 1. Khai Báo Lớp & Các Thuộc Tính (Lines 21 – 28)

```java
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class TenantContextFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TenantContextFilter.class);

    public static final String TENANT_HEADER = "X-Tenant-Id";
```

#### Giải thích chi tiết:
* `@Component`: Tự động nạp vào mọi microservice khi import `common-library`.
* `@Order(Ordered.HIGHEST_PRECEDENCE + 5)`: Thiết lập thứ tự chạy rất cao trong chuỗi Servlet Filter, đảm bảo context của Tenant được thiết lập **trước khi** các filter khác (như Security Filter) hoặc Controller chạy tới.
* `extends OncePerRequestFilter`: Chạy đúng 1 lần duy nhất cho mỗi HTTP request gửi tới service.
* `public static final String TENANT_HEADER = "X-Tenant-Id";`: Tên header nội bộ chứa UUID của gian hàng.

---

### 2. Hàm `doFilterInternal` (Lines 30 – 53)

> **Mục đích:** Đón nhận request, chuyển đổi chuỗi header thành UUID, nạp vào `TenantContextHolder` và xóa sạch trong khối `finally`.

```java
    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String headerValue = request.getHeader(TENANT_HEADER);

        if (headerValue != null && !headerValue.isBlank()) {
            try {
                UUID tenantId = UUID.fromString(headerValue.trim());
                TenantContextHolder.setTenantId(tenantId);
                log.debug("TenantContextHolder bound with tenantId: {} from header {}", tenantId, TENANT_HEADER);
            } catch (IllegalArgumentException ex) {
                log.warn("Invalid format for header '{}': {}", TENANT_HEADER, headerValue);
                response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid " + TENANT_HEADER + " format. Must be a valid UUID.");
                return;
            }
        }

        try {
            filterChain.doFilter(request, response);
        } finally {
            TenantContextHolder.clear();
            log.trace("TenantContextHolder cleared for thread: {}", Thread.currentThread().getName());
        }
    }
```

#### Giải thích từng dòng code:
1. `String headerValue = request.getHeader(TENANT_HEADER);`: Đọc giá trị header `X-Tenant-Id`. Header này đã được API Gateway xác thực và làm giàu từ JWT Token trước đó.
2. `if (headerValue != null && !headerValue.isBlank())`: Nếu request có kèm tenant ID (các API nội bộ hoặc được Gateway forward xuống).
3. `UUID tenantId = UUID.fromString(headerValue.trim());`: Chuyển đổi chuỗi String sang đối tượng `UUID` chuẩn của Java.
4. `TenantContextHolder.setTenantId(tenantId);`: **Gắn Tenant vào luồng hiện tại**: Toàn bộ các câu query JPA hoặc logic nghiệp vụ trong Service ở luồng này đều sẽ đọc được `tenantId`.
5. `catch (IllegalArgumentException ex)`: Nếu client hoặc bên gọi truyền chuỗi không đúng định dạng UUID (ví dụ: `123-abc`), chặn lại ngay bằng mã lỗi `HTTP 400 Bad Request`, không để request đi sâu vào hệ thống gây lỗi Exception không mong muốn.
6. `try { filterChain.doFilter(request, response); }`: Cho phép request tiếp tục đi tới Controller và Service để thực thi nghiệp vụ.
7. `finally { TenantContextHolder.clear(); }`: **Bảo vệ rò rỉ bộ nhớ (Memory Leak Protection)**:
   * Sau khi request xử lý xong (kể cả khi thành công hay bị lỗi Exception), khối `finally` luôn được gọi.
   * Gọi `clear()` để xóa sạch `ThreadLocal`. Vì máy chủ Tomcat sử dụng Thread Pool, nếu không xóa, thread này khi xử lý request tiếp theo của một cửa hàng khác sẽ vô tình giữ lại `tenantId` cũ, dẫn đến rò rỉ dữ liệu cực kỳ nguy hiểm.

---

## PHẦN B: `TenantContextHolder.java`

> **Mục đích:** Là kho lưu trữ dữ liệu của Tenant trong bộ nhớ RAM theo từng Thread riêng biệt (`ThreadLocal`), tương tự cơ chế `SecurityContextHolder` của Spring Security.

```java
public final class TenantContextHolder {

    private static final ThreadLocal<UUID> CURRENT_TENANT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> SYSTEM_SCOPE =
            ThreadLocal.withInitial(() -> false);

    private TenantContextHolder() {}
```

* `CURRENT_TENANT = new ThreadLocal<>()`: Mỗi luồng (Thread) xử lý request sẽ có một biến `UUID` riêng biệt trong vùng nhớ của nó. Luồng của Quán A sẽ không bao giờ nhìn thấy hoặc can thiệp được vào luồng của Quán B.
* `SYSTEM_SCOPE`: Cờ đánh dấu luồng này có đang chạy ở quyền Quản trị hệ thống (System Scope) hay không. Khi bật cờ này, các bộ lọc Multi-tenancy sẽ tạm thời được bỏ qua để chạy các tác vụ liên gian hàng (ví dụ: tác vụ Cron job hàng đêm tổng hợp số liệu toàn hệ thống).
* `private TenantContextHolder() {}`: Constructor riêng tư để ngăn chặn việc khởi tạo đối tượng (Utility class).

---

### Các Hàm Trong `TenantContextHolder`

#### 1. `setTenantId(UUID tenantId)` (Lines 29 – 31)
```java
    public static void setTenantId(UUID tenantId) {
        CURRENT_TENANT.set(tenantId);
    }
```
* Gán giá trị UUID vào biến `ThreadLocal` của luồng hiện tại.

#### 2. `getTenantId()` (Lines 36 – 38)
```java
    public static UUID getTenantId() {
        return CURRENT_TENANT.get();
    }
```
* Lấy ra UUID của tenant hiện tại đang chạy trong luồng. Trả về `null` nếu request không có ngữ cảnh tenant (ví dụ: API đăng ký tài khoản).

#### 3. `requireTenantId()` (Lines 51 – 58)
```java
    public static UUID requireTenantId() {
        UUID tenantId = CURRENT_TENANT.get();
        if (tenantId == null) {
            throw new IllegalStateException(
                    "Tenant context is missing for tenant-scoped operation");
        }
        return tenantId;
    }
```
* **Bảo vệ chặt chẽ (Fail-fast):** Dùng trong các hàm nghiệp vụ bắt buộc phải có tenant (ví dụ: `ProductService.createProduct()`, `StaffService.createStaff()`).
* Nếu lập trình viên gọi hàm này trong một bối cảnh không có tenant, hệ thống sẽ ném ngay `IllegalStateException` thay vì để câu lệnh chạy sai gây hỏng cơ sở dữ liệu.

#### 4. `clear()` (Lines 82 – 85)
```java
    public static void clear() {
        CURRENT_TENANT.remove();
        SYSTEM_SCOPE.remove();
    }
```
* Gọi phương thức `.remove()` của `ThreadLocal` để giải phóng hoàn toàn ô nhớ trong Garbage Collector của Java Virtual Machine.

#### 5. `executeAsSystem(Supplier<T> action)` (Lines 93 – 101)
```java
    public static <T> T executeAsSystem(Supplier<T> action) {
        Objects.requireNonNull(action, "Action must not be null");
        boolean prevScope = isSystemScope();
        try {
            setSystemScope(true);
            return action.get();
        } finally {
            setSystemScope(prevScope);
        }
    }
```
* **Scoped Execution Pattern:** Cho phép thực thi một đoạn mã nghiệp vụ dưới quyền System (vượt qua mọi bộ lọc tenant), và **tự động khôi phục** trạng thái ban đầu trong khối `finally` kể cả khi đoạn mã có văng Exception.
