package com.bf.auth.service;

import com.bf.auth.service.impl.TotpServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Unit Test: TotpService (RFC 6238)")
class TotpServiceTest {

    private TotpService totpService;

    @BeforeEach
    void setUp() {
        totpService = new TotpServiceImpl();
    }

    @Test
    @DisplayName("Sinh khóa bí mật Base32 ngẫu nhiên hợp lệ")
    void testGenerateSecret() {
        String secret = totpService.generateSecret();
        assertThat(secret).isNotNull();
        assertThat(secret.length()).isEqualTo(32);
        assertThat(secret).matches("^[A-Z2-7]+$");
    }

    @Test
    @DisplayName("Tạo mã QR URI theo chuẩn otpauth://")
    void testGenerateQrCodeUri() {
        String secret = "JBSWY3DPEHPK3PXP";
        String uri = totpService.generateQrCodeUri(secret, "admin@platform.com", "BusinessPlatform");

        assertThat(uri).startsWith("otpauth://totp/");
        assertThat(uri).contains("secret=JBSWY3DPEHPK3PXP");
        assertThat(uri).contains("issuer=BusinessPlatform");
    }

    @Test
    @DisplayName("Sinh mã 6 số chính xác và kiểm tra xác thực khớp")
    void testGenerateAndVerifyCode() {
        String secret = totpService.generateSecret();
        long now = Instant.now().getEpochSecond();
        String code = totpService.generateCode(secret, now);

        assertThat(code).matches("^\\d{6}$");
        boolean isValid = totpService.verifyCode(secret, code);
        assertThat(isValid).isTrue();
    }

    @Test
    @DisplayName("Từ chối mã không đúng hoặc sai định dạng")
    void testVerifyCode_Invalid() {
        String secret = totpService.generateSecret();

        assertThat(totpService.verifyCode(secret, "000000")).isFalse();
        assertThat(totpService.verifyCode(secret, "invalid")).isFalse();
        assertThat(totpService.verifyCode(secret, null)).isFalse();
        assertThat(totpService.verifyCode(null, "123456")).isFalse();
    }
}

