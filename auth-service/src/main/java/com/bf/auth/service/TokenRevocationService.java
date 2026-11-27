package com.bf.auth.service;

import java.util.UUID;

/**
 * Service quản lý việc thu hồi token và kiểm tra token trong danh sách đen (Blacklist).
 */
public interface TokenRevocationService {

    /**
     * Thu hồi một JWT Bearer token và lưu mã định danh jti vào authoritative PostgreSQL state với TTL tương ứng.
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
    /** @deprecated A JTI without its verified issuer/credential is insufficient for admission. */
    @Deprecated
    boolean isTokenRevoked(String jti);

    /**
     * Thu hồi toàn bộ các phiên làm việc của một người dùng (khi đổi mật khẩu hoặc đăng xuất toàn bộ).
     * Thiết lập mốc thời gian thu hồi trong PostgreSQL để Gateway từ chối mọi token được phát hành trước hoặc tại mốc này.
     *
     * @param userId UUID của người dùng
     */
    void revokeAllUserTokens(UUID userId);

    /**
     * Kiểm tra xem token của người dùng phát hành tại thời điểm iatEpochSeconds đã bị thu hồi hay chưa.
     *
     * @param userId UUID của người dùng
     * @param iatEpochSeconds Thời điểm phát hành token (claim iat)
     * @return true nếu token phát hành trước hoặc tại thời điểm thu hồi
     */
    /** @deprecated AccessVerificationService requires a verified security revision, not an iat cutoff. */
    @Deprecated
    boolean isUserTokenRevoked(UUID userId, long iatEpochSeconds);

    /**
     * Thu hồi toàn bộ các phiên làm việc của một tenant (khi SUPER_ADMIN khóa gian hàng).
     * Thiết lập mốc thời gian thu hồi trong PostgreSQL để Gateway từ chối mọi token của tenant được phát hành trước hoặc tại mốc này.
     *
     * @param tenantId UUID của tenant
     */
    void revokeTenant(UUID tenantId);

    /**
     * Hủy bỏ trạng thái khóa của một tenant trong danh sách đen khi tenant được mở khóa.
     *
     * @param tenantId UUID của tenant
     */
    void unrevokeTenant(UUID tenantId);

    /**
     * Kiểm tra xem token của tenant phát hành tại thời điểm iatEpochSeconds đã bị thu hồi do khóa tenant hay chưa.
     *
     * @param tenantId UUID của tenant
     * @param iatEpochSeconds Thời điểm phát hành token (claim iat)
     * @return true nếu token phát hành trước hoặc tại thời điểm khóa tenant
     */
    /** @deprecated Unlock preserves monotonic revisions; timestamps cannot authorize a token. */
    @Deprecated
    boolean isTenantRevoked(UUID tenantId, long iatEpochSeconds);
}
