package com.bf.kitchen.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class KitchenLegacySecretVerifier {
    private final String gatewaySecret;

    private final String orderSecret;

    public KitchenLegacySecretVerifier(
            @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
            String gatewaySecret,
            @Value("${kitchen.order-secret:kitchen-internal-secret}") String orderSecret
    ) {
        this.gatewaySecret = gatewaySecret;
        this.orderSecret = orderSecret;
    }

    public boolean isAuthorized(String supplied) {
        if (supplied == null || supplied.isBlank()) {
            return false;
        }
        byte[] suppliedBytes = supplied.getBytes(StandardCharsets.UTF_8);
        boolean matchesGateway = matches(gatewaySecret, suppliedBytes);
        boolean matchesOrder = matches(orderSecret, suppliedBytes);
        return matchesGateway || matchesOrder;
    }

    private static boolean matches(String expected, byte[] supplied) {
        return expected != null && !expected.isBlank()
                && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), supplied);
    }
}
