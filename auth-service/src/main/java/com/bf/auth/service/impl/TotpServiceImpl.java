package com.bf.auth.service.impl;

import com.bf.auth.service.TotpService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;

@Slf4j
@Service
public class TotpServiceImpl implements TotpService {

    private static final String HMAC_ALGORITHM = "HmacSHA1";
    private static final int TIME_STEP_SECONDS = 30;
    private static final int CODE_DIGITS = 6;
    private static final int DIGIT_MODULO = 1_000_000;
    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    private final SecureRandom secureRandom = new SecureRandom();

    @Override
    public String generateSecret() {
        byte[] buffer = new byte[20]; // 160 bits
        secureRandom.nextBytes(buffer);
        return encodeBase32(buffer);
    }

    @Override
    public String generateQrCodeUri(String secret, String accountName, String issuer) {
        String encodedAccount = URLEncoder.encode(accountName, StandardCharsets.UTF_8);
        String encodedIssuer = URLEncoder.encode(issuer, StandardCharsets.UTF_8);
        return String.format("otpauth://totp/%s:%s?secret=%s&issuer=%s&algorithm=SHA1&digits=%d&period=%d",
                encodedIssuer, encodedAccount, secret, encodedIssuer, CODE_DIGITS, TIME_STEP_SECONDS);
    }

    @Override
    public String generateCode(String secret, long epochSeconds) {
        long timeWindow = epochSeconds / TIME_STEP_SECONDS;
        byte[] key = decodeBase32(secret);
        byte[] data = ByteBuffer.allocate(8).putLong(timeWindow).array();

        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(key, HMAC_ALGORITHM));
            byte[] hash = mac.doFinal(data);

            // Dynamic truncation (RFC 4226)
            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);

            int otp = binary % DIGIT_MODULO;
            return String.format("%06d", otp);
        } catch (Exception e) {
            log.error("Error generating TOTP code: {}", e.getMessage(), e);
            throw new IllegalStateException("Failed to generate TOTP code", e);
        }
    }

    @Override
    public boolean verifyCode(String secret, String code) {
        if (secret == null || secret.isBlank() || code == null || !code.matches("^\\d{6}$")) {
            return false;
        }

        long currentSeconds = Instant.now().getEpochSecond();
        // Kiểm tra window: [t - 1, t, t + 1]
        for (int i = -1; i <= 1; i++) {
            long checkSeconds = currentSeconds + (i * TIME_STEP_SECONDS);
            String expectedCode = generateCode(secret, checkSeconds);
            if (expectedCode.equals(code)) {
                return true;
            }
        }
        return false;
    }

    private String encodeBase32(byte[] data) {
        StringBuilder result = new StringBuilder();
        int buffer = 0;
        int bitsLeft = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                bitsLeft -= 5;
                result.append(BASE32_ALPHABET.charAt((buffer >> bitsLeft) & 0x1F));
            }
        }
        if (bitsLeft > 0) {
            buffer = buffer << (5 - bitsLeft);
            result.append(BASE32_ALPHABET.charAt(buffer & 0x1F));
        }
        return result.toString();
    }

    private byte[] decodeBase32(String base32) {
        String clean = base32.toUpperCase().replaceAll("[^A-Z2-7]", "");
        ByteBuffer byteBuffer = ByteBuffer.allocate((clean.length() * 5) / 8);
        int buffer = 0;
        int bitsLeft = 0;
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            int val = BASE32_ALPHABET.indexOf(c);
            if (val == -1) {
                throw new IllegalArgumentException("Illegal character in Base32 string: " + c);
            }
            buffer = (buffer << 5) | val;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                bitsLeft -= 8;
                byteBuffer.put((byte) ((buffer >> bitsLeft) & 0xFF));
            }
        }
        return byteBuffer.array();
    }
}

