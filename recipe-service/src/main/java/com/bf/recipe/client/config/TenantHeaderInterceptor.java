package com.bf.recipe.client.config;

import com.bf.common.multitenancy.TenantContextHolder;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;
import java.util.UUID;

/**
 * Interceptor tự động gắn header 'X-Tenant-Id' vào mọi HTTP request gửi sang các microservices khác.
 */
public class TenantHeaderInterceptor implements ClientHttpRequestInterceptor {

    public static final String TENANT_HEADER = "X-Tenant-Id";

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
        UUID tenantId = TenantContextHolder.getTenantId();
        if (tenantId != null && request.getHeaders().getFirst(TENANT_HEADER) == null) {
            request.getHeaders().set(TENANT_HEADER, tenantId.toString());
        }
        return execution.execute(request, body);
    }
}

