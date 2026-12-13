package com.bf.gateway.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.server.RequestPredicates;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerResponse;

import java.net.URI;
import java.util.List;
import java.util.Map;

@Configuration
public class GatewayOpenApiConfig {

    private static final String SWAGGER_INITIALIZER_JS =
            """
            window.onload = function() {
              window.ui = SwaggerUIBundle({
                urls: [
                  { name: "Auth Service", url: "/v3/api-docs/auth-service" },
                  { name: "Catalog Service", url: "/v3/api-docs/catalog-service" },
                  { name: "Recipe Service", url: "/v3/api-docs/recipe-service" },
                  { name: "Inventory Service", url: "/v3/api-docs/inventory-service" },
                  { name: "Cashflow Service", url: "/v3/api-docs/cashflow-service" },
                  { name: "Order Service", url: "/v3/api-docs/order-service" },
                  { name: "Table Service", url: "/v3/api-docs/table-service" },
                  { name: "Kitchen Service", url: "/v3/api-docs/kitchen-service" },
                  { name: "API Gateway", url: "/v3/api-docs" }
                ],
                "urls.primaryName": "Auth Service",
                dom_id: '#swagger-ui',
                deepLinking: true,
                presets: [
                  SwaggerUIBundle.presets.apis,
                  SwaggerUIStandalonePreset
                ],
                plugins: [
                  SwaggerUIBundle.plugins.DownloadUrl
                ],
                layout: "StandaloneLayout"
              });
            };
            """;

    @Bean
    public OpenAPI gatewayOpenAPI() {
        OpenAPI api = new OpenAPI();
        api.addExtension(
                "x-access-admission",
                Map.of(
                        "positiveCacheMillis",
                        0,
                        "verificationDeadlineMillis",
                        750,
                        "admissionDeadlineMillis",
                        1000,
                        "responses",
                        Map.of(
                                "401",
                                "Invalid, unsupported, revoked or expired credential",
                                "403",
                                "Access scope or status forbidden",
                                "503",
                                "Authority unavailable or admission deadline exceeded"),
                        "errorFields",
                        List.of("timestamp", "status", "error", "message", "path")));
        return api.info(
                new Info()
                        .title("Business Platform - Centralized API Gateway Documentation")
                        .version("1.0.0")
                        .description(
                                "Cổng thông tin tập trung Swagger UI cho toàn bộ hệ sinh thái"
                                    + " Microservices. Chọn service tương ứng từ danh sách dropdown"
                                    + " phía trên để khám phá API và test trực tiếp qua Gateway.")
                        .contact(
                                new Contact()
                                        .name("Business Platform Core Architecture Team")
                                        .email("architect@bf.com"))
                        .license(new License().name("Apache 2.0").url("https://springdoc.org")));
    }

    @Bean
    public RouterFunction<ServerResponse> swaggerUiRouter() {
        MediaType jsMediaType = MediaType.parseMediaType("application/javascript");
        return RouterFunctions.route(
                        RequestPredicates.GET("/swagger-ui.html")
                                .or(RequestPredicates.GET("/swagger-ui"))
                                .or(RequestPredicates.GET("/swagger-ui/index.html")),
                        req ->
                                ServerResponse.temporaryRedirect(
                                                URI.create("/webjars/swagger-ui/index.html"))
                                        .build())
                .andRoute(
                        RequestPredicates.GET("/webjars/swagger-ui/swagger-initializer.js")
                                .or(RequestPredicates.GET("/swagger-ui/swagger-initializer.js")),
                        req ->
                                ServerResponse.ok()
                                        .contentType(jsMediaType)
                                        .bodyValue(SWAGGER_INITIALIZER_JS));
    }
}
