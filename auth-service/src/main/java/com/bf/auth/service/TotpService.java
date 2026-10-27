package com.bf.auth.service;

public interface TotpService {

    /**
     * Sinh khóa bí mật ngẫu nhiên (160 bits) mã hóa Base32.
     */
    String generateSecret();

    /**
     * Tạo mã URI otpauth:// phục vụ quét mã QR trên Google Authenticator.
     */
    String generateQrCodeUri(String secret, String accountName, String issuer);

    /**
     * Tạo mã 6 chữ số TOTP từ khóa bí mật tại thời điểm chỉ định.
     */
    String generateCode(String secret, long epochSeconds);

    /**
     * Xác thực mã 6 chữ số TOTP từ người dùng (hỗ trợ kiểm tra lệch +- 1 chu kỳ 30s).
     */
    boolean verifyCode(String secret, String code);
}

