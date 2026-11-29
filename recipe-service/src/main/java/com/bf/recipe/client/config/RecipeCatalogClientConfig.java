package com.bf.recipe.client.config;

import com.bf.common.multitenancy.TenantContextHolder;
import java.net.InetAddress;
import java.net.URI;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Dedicated outbound profile; it deliberately does not use the shared-secret tenant interceptor. */
@Configuration(proxyBeanMethods = false)
public class RecipeCatalogClientConfig {
    @Bean("recipeCatalogProductReferenceClient")
    RestClient recipeCatalogProductReferenceClient(
            @Value("${services.catalog.url:http://localhost:8081}") String catalogUrl,
            @Value("${recipe.catalog.product-reference.credential:}") String credential,
            @Value("${services.client.connect-timeout-ms:2000}") int connectTimeoutMs,
            @Value("${services.client.read-timeout-ms:3000}") int readTimeoutMs,
            @Value("${bf.service-trust.environment:}") String environment,
            @Value("${bf.service-trust.allow-loopback-http:false}") boolean allowLoopbackHttp) {
        var uri = URI.create(catalogUrl);
        var requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        requestFactory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return RestClient.builder().baseUrl(catalogUrl).requestFactory(requestFactory).requestInterceptor((request, body, execution) -> {
            if ("http".equalsIgnoreCase(uri.getScheme()) && !isolatedLoopbackQa(uri, environment, allowLoopbackHttp)) {
                throw new IllegalStateException("Catalog service trust requires HTTPS");
            }
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
                throw new IllegalStateException("Catalog service URL scheme is not supported");
            }
            if (credential == null || !credential.matches("[A-Za-z0-9_-]{43}")) {
                throw new IllegalStateException("Recipe Catalog service credential is unavailable");
            }
            UUID tenant = TenantContextHolder.requireTenantId();
            request.getHeaders().setBearerAuth(credential);
            request.getHeaders().set("X-Tenant-Id", tenant.toString());
            request.getHeaders().set("X-Request-Id", UUID.randomUUID().toString());
            request.getHeaders().remove("X-Branch-Id");
            request.getHeaders().remove("X-Internal-Secret");
            request.getHeaders().remove("X-User-Id");
            request.getHeaders().remove("X-User-Role");
            request.getHeaders().remove("X-BF-Delegated-Token");
            return execution.execute(request, body);
        }).build();
    }

    private static boolean isolatedLoopbackQa(URI uri, String environment, boolean allowLoopbackHttp) {
        if (!allowLoopbackHttp || !"isolated-qa".equals(environment)
                || System.getenv("BF_QA_RUN_ID") == null
                || !System.getenv("BF_QA_RUN_ID").matches("[a-f0-9]{32}")
                || uri.getHost() == null) return false;
        try {
            return InetAddress.getByName(uri.getHost()).isLoopbackAddress()
                    && Set.of("127.0.0.1", "localhost", "::1").contains(uri.getHost().toLowerCase());
        } catch (Exception invalidHost) {
            return false;
        }
    }
}
