package com.bf.auth.service;

/**
 * Service quản lý việc theo dõi các lần đăng nhập thất bại và cơ chế khóa tạm tài khoản.
 */
public interface LoginAttemptService {

    /**
     * Ghi nhận một lần đăng nhập thất bại.
     * Tăng số lần thử sai, nếu đạt ngưỡng MAX_ATTEMPTS thì tạm khóa tài khoản.
     *
     * @param email Email tài khoản đăng nhập
     */
    void recordLoginFailure(String email);

    /**
     * Ghi nhận đăng nhập thành công.
     * Xóa các biến đếm số lần sai và trạng thái khóa của email.
     *
     * @param email Email tài khoản đăng nhập
     */
    void recordLoginSuccess(String email);

    /**
     * Kiểm tra xem tài khoản email có đang bị tạm khóa hay không.
     *
     * @param email Email tài khoản
     * @return true nếu đang bị khóa
     */
    boolean isBlocked(String email);

    /**
     * Lấy số giây còn lại mà tài khoản bị khóa.
     *
     * @param email Email tài khoản
     * @return Số giây còn lại, hoặc 0 nếu không bị khóa
     */
    long getRemainingLockoutSeconds(String email);

    /**
     * Lấy số lần đăng nhập thất bại hiện tại.
     *
     * @param email Email tài khoản
     * @return Số lần đăng nhập sai
     */
    int getFailedAttempts(String email);
}
