package com.bf.auth.service;

import com.bf.auth.entity.PasswordResetToken;
import com.bf.auth.entity.User;

/**
 * Dịch vụ sinh, quản lý và xác thực token đặt lại mật khẩu một lần (Single-use reset token).
 */
public interface PasswordResetTokenService {

    /**
     * Sinh token đặt lại mật khẩu ngẫu nhiên an toàn (32-byte high entropy),
     * băm SHA-256 lưu vào database và trả về chuỗi token thô (raw token) để gửi qua email.
     *
     * @param user Thực thể User cần đặt lại mật khẩu
     * @return Chuỗi token thô (raw token)
     */
    String generateAndSaveToken(User user);

    /**
     * Xác thực chuỗi raw token:
     * - Băm SHA-256 chuỗi raw token và tìm trong database.
     * - Kiểm tra token chưa được sử dụng (used = false) và còn trong thời hạn hiệu lực.
     * Ném BadRequestException nếu không hợp lệ hoặc đã hết hạn.
     *
     * @param rawToken Chuỗi token thô từ liên kết email
     * @return Thực thể PasswordResetToken hợp lệ
     */
    PasswordResetToken validateToken(String rawToken);

    /**
     * Đánh dấu token đã được sử dụng (used = true, used_at = now).
     *
     * @param token Thực thể token cần đánh dấu
     */
    void markTokenUsed(PasswordResetToken token);

    /**
     * Kiểm tra nhanh xem raw token có hợp lệ không (dùng cho API validate token trước khi hiển thị form).
     *
     * @param rawToken Chuỗi token thô
     * @return true nếu token tồn tại, chưa dùng và chưa hết hạn
     */
    boolean isTokenValid(String rawToken);
}
