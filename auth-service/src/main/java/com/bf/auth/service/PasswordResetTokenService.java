package com.bf.auth.service;

import com.bf.auth.entity.User;
import java.util.UUID;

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
     * Consume a usable token in the caller's password-change transaction.
     * Returns its owner only after exclusive consumption; rollback restores the token.
     * Expiry is checked using the database clock after acquiring the token row lock.
     *
     * @param rawToken Chuỗi token thô từ liên kết email
     * @return user identity bound to the consumed token
     */
    UUID consumeToken(String rawToken);

    /**
     * Kiểm tra nhanh xem raw token có hợp lệ không (dùng cho API validate token trước khi hiển thị form).
     *
     * @param rawToken Chuỗi token thô
     * @return true nếu token tồn tại, chưa dùng và chưa hết hạn
     */
    boolean isTokenValid(String rawToken);
}
