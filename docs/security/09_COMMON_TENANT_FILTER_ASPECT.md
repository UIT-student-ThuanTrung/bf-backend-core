# Chi Tiết Mã Nguồn: `TenantFilterAspect.java`, `TenantEntityListener.java` & `BaseTenantEntity.java`

> **Đường dẫn tệp:**
> * [`common-library/src/main/java/com/bf/common/multitenancy/TenantFilterAspect.java`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/multitenancy/TenantFilterAspect.java)
> * [`common-library/src/main/java/com/bf/common/multitenancy/TenantEntityListener.java`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/multitenancy/TenantEntityListener.java)
> * [`common-library/src/main/java/com/bf/common/multitenancy/BaseTenantEntity.java`](file:///d:/bf-backend-core/common-library/src/main/java/com/bf/common/multitenancy/BaseTenantEntity.java)  
> **Module:** `common-library`  
> **Thành phần:** AOP Aspect, JPA Entity Listener & Hibernate Filter Definition  
> **Vai trò:** Tự động hóa 100% cơ chế cách ly dữ liệu đa khách thuê ở tầng Database. Tự động chèn điều kiện `WHERE tenant_id = ?` vào tất cả các câu lệnh SQL truy vấn và tự động điền `tenantId` khi lưu dữ liệu mới, loại bỏ hoàn toàn nguy cơ rò rỉ dữ liệu do lỗi con người.

---

## PHẦN A: `BaseTenantEntity.java`

> **Mục đích:** Là lớp cha trừu tượng (Mapped Superclass) cho tất cả các bảng dữ liệu cần phân lập đa gian hàng (ví dụ: `Product`, `Category`, `User`, `Order`, `Table`...).

```java
@MappedSuperclass
@FilterDef(
        name = "tenantFilter",
        parameters = @ParamDef(name = "tenantId", type = UUID.class)
)
@Filter(
        name = "tenantFilter",
        condition = "tenant_id = :tenantId"
)
@EntityListeners(TenantEntityListener.class)
@Getter
@Setter
public abstract class BaseTenantEntity {

    @Column(name = "tenant_id")
    private UUID tenantId;
}
```

### Giải thích chi tiết:
1. `@MappedSuperclass`: Khai báo với Hibernate rằng class này không sinh ra một bảng độc lập, mà các trường của nó (`tenant_id`) sẽ được kế thừa vào các bảng con trong cơ sở dữ liệu.
2. `@FilterDef(name = "tenantFilter", parameters = @ParamDef(name = "tenantId", type = UUID.class))`:
   * Định nghĩa một **Hibernate Filter** mang tên `"tenantFilter"`.
   * Khai báo tham số đầu vào tên là `tenantId` có kiểu dữ liệu là `UUID`.
3. `@Filter(name = "tenantFilter", condition = "tenant_id = :tenantId")`:
   * **Điều kiện lọc tự động:** Mỗi khi filter này được kích hoạt, bất kỳ câu lệnh SQL `SELECT` nào tác động lên entity con đều sẽ được Hibernate tự động gắn thêm mệnh đề:
     $$\text{WHERE ... AND tenant\_id = :tenantId}$$
4. `@EntityListeners(TenantEntityListener.class)`: Gắn trình lắng nghe sự kiện JPA để kích hoạt tự động gán giá trị khi `INSERT`.
5. `@Column(name = "tenant_id") private UUID tenantId;`: Khai báo trường lưu trữ khóa ngoại định danh cửa hàng sở hữu bản ghi.

---

## PHẦN B: `TenantEntityListener.java`

> **Mục đích:** Lắng nghe sự kiện trước khi lưu dữ liệu (`@PrePersist`) để tự động điền `tenantId`.

```java
public class TenantEntityListener {

    private static final Logger log = LoggerFactory.getLogger(TenantEntityListener.class);

    @PrePersist
    public void prePersist(BaseTenantEntity entity) {
        if (entity.getTenantId() == null) {
            UUID tenantId = TenantContextHolder.getTenantId();
            if (tenantId != null) {
                entity.setTenantId(tenantId);
                log.debug("Auto-populated tenantId '{}' on entity {}", tenantId, entity.getClass().getSimpleName());
            }
        }
    }
}
```

### Giải thích từng dòng code:
1. `@PrePersist`: Callback của chuẩn JPA/Hibernate, được kích hoạt ngay trước khi câu lệnh SQL `INSERT` được đẩy xuống cơ sở dữ liệu.
2. `if (entity.getTenantId() == null)`: Kiểm tra nếu thực thể chưa được gán `tenantId` (trường hợp lập trình viên tạo mới đối tượng: `Product.builder().name("Trà sữa").build()`).
3. `UUID tenantId = TenantContextHolder.getTenantId();`: Đọc ID cửa hàng hiện tại từ `ThreadLocal` đã được `TenantContextFilter` lưu trữ trước đó.
4. `entity.setTenantId(tenantId);`: **Tự động điền ID cửa hàng vào entity**: Lập trình viên không bao giờ cần phải viết `product.setTenantId(...)` thủ công trong code nghiệp vụ.

---

## PHẦN C: `TenantFilterAspect.java`

> **Mục đích:** Sử dụng Lập trình hướng khía cạnh (AOP - Aspect-Oriented Programming) để tự động "đánh chặn" trước khi bất kỳ Service hoặc Repository nào chạy, mở Session Hibernate và kích hoạt `tenantFilter` với `tenantId` của luồng hiện tại.

```java
@Aspect
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class TenantFilterAspect {

    private static final Logger log = LoggerFactory.getLogger(TenantFilterAspect.class);

    public static final String FILTER_NAME = "tenantFilter";
    public static final String PARAM_TENANT_ID = "tenantId";

    private final EntityManager entityManager;

    public TenantFilterAspect(EntityManager entityManager) {
        this.entityManager = entityManager;
    }
```

* `@Aspect`: Khai báo đây là một Aspect của Spring AOP.
* `@Order(Ordered.LOWEST_PRECEDENCE)`: Chạy sau khi các giao dịch `@Transactional` đã được khởi tạo, đảm bảo `EntityManager` đã sẵn sàng gắn kết với Hibernate Session.

---

### Hàm 1: `applyTenantFilter()` (Lines 36 – 64)

```java
    @Before("execution(* com.bf..service..*.*(..)) || " +
            "execution(* com.bf..repository..*.*(..)) || " +
            "@within(org.springframework.transaction.annotation.Transactional) || " +
            "@annotation(org.springframework.transaction.annotation.Transactional)")
    public void applyTenantFilter() {
        Session session = getSession();
        if (session == null) {
            return;
        }

        if (TenantContextHolder.isSystemScope()) {
            if (session.getEnabledFilter(FILTER_NAME) != null) {
                session.disableFilter(FILTER_NAME);
                log.debug("System scope active: disabled Hibernate filter '{}'", FILTER_NAME);
            }
            return;
        }

        UUID tenantId = TenantContextHolder.getTenantId();
        if (tenantId != null) {
            session.enableFilter(FILTER_NAME).setParameter(PARAM_TENANT_ID, tenantId);
            log.debug("Enabled Hibernate filter '{}' with tenantId: {}", FILTER_NAME, tenantId);
        } else {
            if (session.getEnabledFilter(FILTER_NAME) != null) {
                session.disableFilter(FILTER_NAME);
                log.debug("No tenant in context: disabled Hibernate filter '{}'", FILTER_NAME);
            }
        }
    }
```

#### Giải thích từng dòng code:
1. `@Before(...)`: Điểm cắt (Pointcut) chỉ định hàm này sẽ được kích hoạt **ngay trước khi**:
   * Bất kỳ phương thức nào trong package `com.bf..service..` hoặc `com.bf..repository..` được gọi.
   * Hoặc bất kỳ hàm nào có annotation `@Transactional`.
2. `Session session = getSession();`: Lấy Hibernate Session hiện tại từ JPA EntityManager.
3. `if (TenantContextHolder.isSystemScope())`:
   * **Xử lý quyền quản trị tối cao (System Scope)**: Nếu request đang chạy dưới quyền System (ví dụ: Job quét dọn dữ liệu toàn hệ thống), ta tắt bộ lọc (`session.disableFilter(...)`) để hệ thống có thể truy vấn xuyên suốt tất cả các tenant.
4. `UUID tenantId = TenantContextHolder.getTenantId();`: Đọc ID cửa hàng của luồng request hiện tại.
5. `if (tenantId != null)`: Nếu có tenant ID:
   * `session.enableFilter(FILTER_NAME).setParameter(PARAM_TENANT_ID, tenantId);`:
   * **Kích hoạt bộ lọc và truyền tham số**: Bật filter `"tenantFilter"` và gán `:tenantId = <tenantId>`. Từ khoảnh khắc này, tất cả các câu truy vấn `findAll()`, `findById()`, `findByName()` sinh ra bởi Hibernate đều bị ép buộc phải mang điều kiện `WHERE tenant_id = '...'`.
6. `else`: Nếu context không có tenant (ví dụ các hàm đăng nhập, đăng ký), vô hiệu hóa filter để tránh lỗi thiếu tham số.

---

### Hàm 2: `getSession()` (Lines 66 – 73)

```java
    private Session getSession() {
        try {
            return entityManager.unwrap(Session.class);
        } catch (Exception ex) {
            log.trace("Could not unwrap Hibernate Session from EntityManager: {}", ex.getMessage());
            return null;
        }
    }
```

#### Giải thích từng dòng code:
1. `entityManager.unwrap(Session.class);`:
   * Chuẩn JPA `EntityManager` không có hàm `enableFilter()`.
   * Phương thức `unwrap()` cho phép bóc tách đối tượng nền tảng bên dưới của nhà cung cấp ORM (ở đây là `org.hibernate.Session`) để truy cập vào các tính năng nâng cao chỉ có trong Hibernate.
2. `catch (Exception ex)`: Bắt lỗi nếu EntityManager chưa sẵn sàng hoặc không phải triển khai của Hibernate, trả về `null` an toàn.
