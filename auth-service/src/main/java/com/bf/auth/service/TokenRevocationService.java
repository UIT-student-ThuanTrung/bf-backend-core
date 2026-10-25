package com.bf.auth.service;

/**
 * Service quản lý việc thu hồi token và kiểm tra token trong danh sách đen (Blacklist).
 */
public interface TokenRevocationService {

    /**
     * Thu hồi một JWT Bearer token và lưu mã định danh jti vào Redis Blacklist với TTL tương ứng.
     *
     * @param token Chuỗi JWT Bearer token
     */
    void revokeToken(String token);

    /**
     * Kiểm tra xem mã jti của token đã bị thu hồi hay chưa.
     *
     * @param jti Mã định danh duy nhất của token (JWT ID)
     * @return true nếu token đã bị thu hồi
     */
    boolean isTokenRevoked(String jti);
}
