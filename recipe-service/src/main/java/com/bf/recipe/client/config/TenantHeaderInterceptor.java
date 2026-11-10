package com.bf.recipe.client.config;

import com.bf.common.multitenancy.TenantContextHolder;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;
import java.util.UUID;

/**
 * Interceptor tự động gắn header 'X-Tenant-Id' và 'X-Internal-Secret'
 * vào mọi HTTP request gửi sang các microservices khác trong hệ thống.
 */
public class TenantHeaderInterceptor implements ClientHttpRequestInterceptor {

    public static final String TENANT_HEADER = "X-Tenant-Id";
    public static final String INTERNAL_SECRET_HEADER = "X-Internal-Secret";

    private final String internalSecret;

    public TenantHeaderInterceptor() {
        this(null);
    }

    public TenantHeaderInterceptor(String internalSecret) {
        this.internalSecret = internalSecret;
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
        UUID tenantId = TenantContextHolder.getTenantId();
        if (tenantId != null && request.getHeaders().getFirst(TENANT_HEADER) == null) {
            request.getHeaders().set(TENANT_HEADER, tenantId.toString());
        }

        if (internalSecret != null && !internalSecret.isBlank() && request.getHeaders().getFirst(INTERNAL_SECRET_HEADER) == null) {
            request.getHeaders().set(INTERNAL_SECRET_HEADER, internalSecret);
        }

        return execution.execute(request, body);
    }
}
