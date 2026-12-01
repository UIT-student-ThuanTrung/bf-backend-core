package com.bf.gateway.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class GatewayRoutesConfig {

    @Value("${INVENTORY_SERVICE_URL:http://localhost:8089}")
    private String inventoryServiceUrl;

    @Value("${CATALOG_SERVICE_URL:http://localhost:8081}")
    private String catalogServiceUrl;

    @Value("${ORDER_SERVICE_URL:http://localhost:8082}")
    private String orderServiceUrl;

    @Value("${AUTH_SERVICE_URL:http://localhost:8083}")
    private String authServiceUrl;

    @Value("${RECIPE_SERVICE_URL:http://localhost:8084}")
    private String recipeServiceUrl;

    @Bean
    public RouteLocator customRouteLocator(RouteLocatorBuilder builder) {
        return builder.routes()
                .route("inventory-service-docs", r -> r
                        .path("/v3/api-docs/inventory-service")
                        .filters(f -> f.rewritePath("/v3/api-docs/inventory-service", "/v3/api-docs"))
                        .uri(inventoryServiceUrl))
                .route("inventory-service-api", r -> r
                        .path("/api/v1/ingredients", "/api/v1/ingredients/**",
                                "/api/v1/stock-balances", "/api/v1/stock-balances/**",
                                "/api/v1/stock-movements", "/api/v1/stock-movements/**",
                                "/api/v1/stock-receipts", "/api/v1/stock-receipts/**",
                                "/api/v1/suppliers", "/api/v1/suppliers/**", "/api/v1/inventory/**")
                        .uri(inventoryServiceUrl))
                // Route 1: Chuyển tiếp OpenAPI Docs của Catalog Service
                .route("catalog-service-docs", r -> r
                        .path("/v3/api-docs/catalog-service")
                        .filters(f -> f.rewritePath("/v3/api-docs/catalog-service", "/v3/api-docs"))
                        .uri(catalogServiceUrl))

                // Route 2: Chuyển tiếp request nghiệp vụ Catalog Service
                .route("catalog-service-api", r -> r
                        .path("/api/v1/products/**", "/api/v1/categories/**")
                        .uri(catalogServiceUrl))

                // Route 3: Chuyển tiếp OpenAPI Docs của Order Service
                .route("order-service-docs", r -> r
                        .path("/v3/api-docs/order-service")
                        .filters(f -> f.rewritePath("/v3/api-docs/order-service", "/v3/api-docs"))
                        .uri(orderServiceUrl))

                // Route 4: Chuyển tiếp request nghiệp vụ Order Service
                .route("order-service-api", r -> r
                        .path("/api/v1/orders", "/api/v1/orders/**")
                        .uri(orderServiceUrl))

                // Route 5: Chuyển tiếp OpenAPI Docs của Auth Service
                .route("auth-service-docs", r -> r
                        .path("/v3/api-docs/auth-service")
                        .filters(f -> f.rewritePath("/v3/api-docs/auth-service", "/v3/api-docs"))
                        .uri(authServiceUrl))

                // Route 6: Chuyển tiếp request nghiệp vụ Auth Service & Platform Admin
                .route("auth-service-api", r -> r
                        .path("/api/v1/auth", "/api/v1/auth/**", "/api/v1/platform", "/api/v1/platform/**")
                        .uri(authServiceUrl))

                // Route 7: Chuyển tiếp OpenAPI Docs của Recipe Service
                .route("recipe-service-docs", r -> r
                        .path("/v3/api-docs/recipe-service")
                        .filters(f -> f.rewritePath("/v3/api-docs/recipe-service", "/v3/api-docs"))
                        .uri(recipeServiceUrl))

                // Route 8: Chuyển tiếp request nghiệp vụ Recipe Service
                .route("recipe-service-api", r -> r
                        .path("/api/v1/recipes", "/api/v1/recipes/**")
                        .uri(recipeServiceUrl))
                .build();
    }
}
