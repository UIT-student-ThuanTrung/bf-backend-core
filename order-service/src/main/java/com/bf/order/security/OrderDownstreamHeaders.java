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
}
