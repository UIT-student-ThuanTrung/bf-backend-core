package com.bf.recipe.client.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

@Configuration
public class RestClientConfig {

    @Value("${services.client.connect-timeout-ms:2000}")
    private int connectTimeoutMs;

    @Value("${services.client.read-timeout-ms:3000}")
    private int readTimeoutMs;

    @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
    private String internalSecretKey;

    @Bean
    public TenantHeaderInterceptor tenantHeaderInterceptor() {
        return new TenantHeaderInterceptor(internalSecretKey);
    }

    @Bean
    public RestClient.Builder restClientBuilder(TenantHeaderInterceptor tenantHeaderInterceptor) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        requestFactory.setReadTimeout(Duration.ofMillis(readTimeoutMs));

        return RestClient.builder()
                .requestFactory(requestFactory)
                .requestInterceptor(tenantHeaderInterceptor);
    }
}

