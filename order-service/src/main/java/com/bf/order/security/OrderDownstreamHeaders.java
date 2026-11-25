package com.bf.order.security;

import com.bf.order.context.OrderScopeContext;
import org.springframework.http.HttpHeaders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Builds an allowlist, never copies incoming headers. Credential belongs to the target service. */
@Component
public final class OrderDownstreamHeaders {
    private final byte[] gatewayCredential;
    public OrderDownstreamHeaders(@Value("${order.gateway-secret}") String gatewayCredential) {
        this.gatewayCredential = gatewayCredential.getBytes(StandardCharsets.UTF_8);
    }

    public HttpHeaders forTarget(String targetCredential) {
        OrderScope scope = OrderScopeContext.require();
        if (targetCredential == null || targetCredential.isBlank()
                || targetCredential.indexOf('\r') >= 0 || targetCredential.indexOf('\n') >= 0
                || MessageDigest.isEqual(gatewayCredential, targetCredential.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("Downstream credential required");
        }
        var headers = new HttpHeaders();
        headers.set("X-Internal-Secret", targetCredential);
        headers.set("X-Tenant-Id", scope.tenantId().toString());
        headers.set("X-Branch-Id", scope.branchId().toString());
        headers.set("X-User-Id", scope.userId().toString());
        return headers;
    }

    /** Service-only mode: actor identity remains inside Order, never impersonated downstream. */
    public HttpHeaders forServiceTarget(String targetCredential) {
        if (targetCredential == null || !targetCredential.matches("[A-Za-z0-9_-]{43}")) {
            throw new IllegalArgumentException("Opaque service credential required");
        }
        if (MessageDigest.isEqual(gatewayCredential, targetCredential.getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("Distinct service credential required");
        }
        var scope = OrderScopeContext.require();
        var headers = new HttpHeaders();
        headers.setBearerAuth(targetCredential);
        headers.set("X-Tenant-Id", scope.tenantId().toString());
        headers.set("X-Branch-Id", scope.branchId().toString());
        return headers;
    }
}
