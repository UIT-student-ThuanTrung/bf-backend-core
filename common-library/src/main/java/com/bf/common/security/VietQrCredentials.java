package com.bf.common.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

public final class VietQrCredentials {
    public static final String AUTH_INTERNAL = "X-VietQr-Auth-Secret";

    public static final String CALLBACK_INTERNAL = "X-VietQr-Callback-Secret";

    private VietQrCredentials() {}

    public static boolean matches(String expected, String provided) {
        return expected != null && !expected.isBlank() && provided != null && !provided.isBlank()
                && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                        provided.getBytes(StandardCharsets.UTF_8));
    }
}
