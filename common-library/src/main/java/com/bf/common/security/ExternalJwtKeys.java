package com.bf.common.security;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;

public final class ExternalJwtKeys {
    // SHA-256 of the compromised public SubjectPublicKeyInfo. Never accept a remounted copy.
    private static final String RETIRED =
            "c5003322fb05601e030ec8bdc94d1dd3e52f9535226de6827cb7bf51a411ebe3";

    private ExternalJwtKeys() {}

    public static String read(String location) throws IOException {
        if (location == null || location.isBlank()) {
            throw new IllegalArgumentException("Missing external JWT key");
        }
        Path path =
                location.startsWith("file:") ? Path.of(URI.create(location)) : Path.of(location);
        if (!path.isAbsolute() || !Files.isRegularFile(path)) {
            throw new IllegalArgumentException("JWT key must be an absolute file");
        }
        return Files.readString(path);
    }

    public static RSAPublicKey publicKey(String pem) throws GeneralSecurityException {
        String body =
                pem.replace("-----BEGIN PUBLIC KEY-----", "")
                        .replace("-----END PUBLIC KEY-----", "")
                        .replaceAll("\\s+", "");
        var spec = new X509EncodedKeySpec(Base64.getDecoder().decode(body));
        var key = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(spec);
        String digest =
                HexFormat.of()
                        .formatHex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
        if (key.getModulus().bitLength() < 2048 || RETIRED.equals(digest)) {
            throw new GeneralSecurityException("Unacceptable JWT key");
        }
        return key;
    }
}
