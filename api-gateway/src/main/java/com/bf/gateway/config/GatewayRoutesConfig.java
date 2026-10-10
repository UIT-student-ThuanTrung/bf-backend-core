package com.bf.gateway.config;

import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class GatewayRoutesConfig {

    @Bean
    public RouteLocator customRouteLocator(RouteLocatorBuilder builder) {
        return builder.routes()
                // Route 1: Chuyển tiếp OpenAPI Docs của Catalog Service
                .route("catalog-service-docs", r -> r
                        .path("/v3/api-docs/catalog-service")
                        .filters(f -> f.rewritePath("/v3/api-docs/catalog-service", "/v3/api-docs"))
                        .uri("http://localhost:8081"))

                // Route 2: Chuyển tiếp request nghiệp vụ Catalog Service
                .route("catalog-service-api", r -> r
                        .path("/api/v1/products", "/api/v1/products/**")
                        .uri("http://localhost:8081"))

                // Route 3: Chuyển tiếp OpenAPI Docs của Order Service
                .route("order-service-docs", r -> r
                        .path("/v3/api-docs/order-service")
                        .filters(f -> f.rewritePath("/v3/api-docs/order-service", "/v3/api-docs"))
                        .uri("http://localhost:8082"))

                // Route 4: Chuyển tiếp request nghiệp vụ Order Service
                .route("order-service-api", r -> r
                        .path("/api/v1/orders", "/api/v1/orders/**")
                        .uri("http://localhost:8082"))

                // Route 5: Chuyển tiếp OpenAPI Docs của Auth Service
                .route("auth-service-docs", r -> r
                        .path("/v3/api-docs/auth-service")
                        .filters(f -> f.rewritePath("/v3/api-docs/auth-service", "/v3/api-docs"))
                        .uri("http://localhost:8083"))

                // Route 6: Chuyển tiếp request nghiệp vụ Auth Service
                .route("auth-service-api", r -> r
                        .path("/api/v1/auth", "/api/v1/auth/**")
                        .uri("http://localhost:8083"))
                .build();
    }
}

