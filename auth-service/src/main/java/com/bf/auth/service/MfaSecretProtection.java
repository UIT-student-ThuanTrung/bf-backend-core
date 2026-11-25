package com.bf.auth.service;

import com.bf.auth.exception.IdentityOperationException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Component
public class MfaSecretProtection {
    private final String keysetFile;
    private final SecureRandom random = new SecureRandom();
    private final ObjectMapper json = new ObjectMapper();
    private record Keys(String active, Map<String, byte[]> values) {
        @Override public String toString() { return "MfaKeys[REDACTED]"; }
    }

    public MfaSecretProtection(@Value("${auth.mfa.keyset-file:}") String keysetFile) {
        this.keysetFile = keysetFile;
    }

    private Keys keys() throws IOException {
        if (keysetFile == null || keysetFile.isBlank()) throw unavailable();
        Path path = Path.of(keysetFile);
        if (!Files.isRegularFile(path) || Files.size(path) > 65536) throw unavailable();
        var document = json.readTree(Files.readString(path));
        String active = document.path("activeKeyId").asText();
        Map<String, byte[]> values = new HashMap<>();
        var fields = document.path("keys").properties().iterator();
        while (fields.hasNext()) {
            var field = fields.next();
            if (!field.getKey().matches("[A-Za-z0-9_-]{1,64}")) throw unavailable();
            byte[] key = Base64.getDecoder().decode(field.getValue().asText());
            if (key.length != 32) throw unavailable();
            values.put(field.getKey(), key);
        }
        if (!values.containsKey(active)) throw unavailable();
        return new Keys(active, values);
    }

    public String encrypt(UUID actor, String purpose, String secret) {
        try {
            Keys keys = keys();
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keys.values().get(keys.active()), "AES"),
                    new GCMParameterSpec(128, nonce));
            cipher.updateAAD(aad(actor, purpose, keys.active()));
            return "v1." + keys.active() + "." + encode(nonce) + "." +
                    encode(cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (IOException | GeneralSecurityException | RuntimeException failure) {
            throw unavailable();
        }
    }

    public String decrypt(UUID actor, String purpose, String encrypted) {
        try {
            String[] parts = encrypted.split("\\.", -1);
            if (parts.length != 4 || !parts[0].equals("v1")) throw unavailable();
            byte[] key = keys().values().get(parts[1]);
            byte[] nonce = Base64.getUrlDecoder().decode(parts[2]);
            if (key == null || nonce.length != 12) throw unavailable();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(aad(actor, purpose, parts[1]));
            return new String(cipher.doFinal(Base64.getUrlDecoder().decode(parts[3])), StandardCharsets.UTF_8);
        } catch (IOException | GeneralSecurityException | RuntimeException failure) {
            throw unavailable();
        }
    }

    private byte[] aad(UUID actor, String purpose, String kid) {
        return ("MFA:v1:" + actor + ":" + purpose + ":" + kid).getBytes(StandardCharsets.UTF_8);
    }

    private String encode(byte[] value) { return Base64.getUrlEncoder().withoutPadding().encodeToString(value); }
    private IdentityOperationException unavailable() { return new IdentityOperationException(503, "MFA_SECRET_PROTECTION_UNAVAILABLE"); }
}
