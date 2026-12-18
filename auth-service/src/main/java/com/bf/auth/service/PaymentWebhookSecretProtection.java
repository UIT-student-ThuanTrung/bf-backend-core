package com.bf.auth.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

@Component
public class PaymentWebhookSecretProtection {

    private final SecureRandom random = new SecureRandom();

    private final String encodedKey;

    public PaymentWebhookSecretProtection(@Value("${auth.payment-settings.webhook-key:}") String encodedKey) {
        this.encodedKey = encodedKey;
    }

    public String generateEncryptedSecret(UUID tenantId, UUID branchId) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        return encrypt(tenantId, branchId, Base64.getUrlEncoder().withoutPadding().encodeToString(secret));
    }

    public String encrypt(UUID tenantId, UUID branchId, String secret) {
        try {
            byte[] key = Base64.getDecoder().decode(encodedKey);
            if (key.length != 32) {
                throw new GeneralSecurityException();
            }

            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            String context = "payment-webhook:v1:" + tenantId + ":" + branchId;
            cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));

            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            return "v1." + encoder.encodeToString(nonce) + "."
                    + encoder.encodeToString(cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (IllegalArgumentException | GeneralSecurityException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Webhook secret protection unavailable");
        }
    }

    public String signCallback(UUID tenantId, UUID branchId, String ciphertext, String claims) {
        try {
            byte[] key = Base64.getDecoder().decode(encodedKey);
            if (key.length != 32) {
                throw new GeneralSecurityException();
            }
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            String input = "vietqr-callback:v1:" + tenantId + ":" + branchId + ":" + ciphertext + ":" + claims;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(input.getBytes(StandardCharsets.UTF_8)));
        } catch (IllegalArgumentException | GeneralSecurityException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Webhook secret protection unavailable");
        }
    }
}
