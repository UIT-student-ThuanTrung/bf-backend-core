package com.bf.common.security;

/**
 * Interface thẩm định Bearer JWT token khi gọi trực tiếp tới microservice (chế độ kiểm thử cục bộ / local test).
 * Giúp tách biệt InternalAuthFilter khỏi các thư viện mật mã học (như Nimbus JOSE) để các service downstream
 * không bị phụ thuộc vào các thư viện crypto nặng nề.
 */
public interface JwtDirectAuthenticator {

    /**
     * Thẩm định Bearer JWT token, nạp thông tin User vào SecurityContext và nạp Tenant vào TenantContextHolder.
     *
     * @param token Chuỗi Bearer token
     * @return true nếu tenant_id được thiết lập bởi token (để filter tự dọn dẹp trong khối finally)
     */
    boolean authenticate(String token);
}
