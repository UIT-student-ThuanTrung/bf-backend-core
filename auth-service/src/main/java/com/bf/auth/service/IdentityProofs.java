package com.bf.auth.service;

import com.bf.auth.dto.request.CreateStoreRequest;
import com.bf.auth.exception.IdentityOperationException;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

@Component
public class IdentityProofs {
    private final SecureRandom random = new SecureRandom();

    public String issue() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public String hash(String proof) {
        if (proof == null || !proof.matches("[A-Za-z0-9_-]{43}")) {
            throw new IdentityOperationException(401, "INVALID_IDENTITY_PROOF");
        }
        byte[] decoded = Base64.getUrlDecoder().decode(proof);
        if (!Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(proof)) {
            throw new IdentityOperationException(401, "INVALID_IDENTITY_PROOF");
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(decoded));
        } catch (GeneralSecurityException failure) {
            throw new IdentityOperationException(503, "IDENTITY_CRYPTO_UNAVAILABLE");
        }
    }

    public String fingerprint(String proof, CreateStoreRequest request) {
        hash(proof);
        try {
            var bytes = new ByteArrayOutputStream();
            try (var data = new DataOutputStream(bytes)) {
                for (String field : new String[]{"FIRST_STORE:v1", request.userId().toString(),
                        request.storeName(), request.tenantCode(), request.password()}) {
                    byte[] value = field.getBytes(StandardCharsets.UTF_8);
                    data.writeInt(value.length);
                    data.write(value);
                }
            }
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(Base64.getUrlDecoder().decode(proof), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(bytes.toByteArray()));
        } catch (GeneralSecurityException | IOException failure) {
            throw new IdentityOperationException(503, "IDENTITY_CRYPTO_UNAVAILABLE");
        }
    }

    public boolean same(String left, String right) {
        return left != null && right != null && MessageDigest.isEqual(
                left.getBytes(StandardCharsets.US_ASCII), right.getBytes(StandardCharsets.US_ASCII));
    }
}
