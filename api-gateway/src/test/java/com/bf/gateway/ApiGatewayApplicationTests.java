package com.bf.gateway;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.config.GlobalCorsProperties;
import org.springframework.cloud.gateway.route.RouteLocator;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class ApiGatewayApplicationTests {

    @Autowired
    private RouteLocator routeLocator;

    @Autowired
    private GatewayProperties gatewayProperties;

    @Autowired
    private GlobalCorsProperties globalCorsProperties;

    @Test
    @DisplayName("Application context should load and routeLocator should be registered")
    void contextLoads() {
        assertThat(routeLocator).isNotNull();
    }

    @Test
    @DisplayName("Gateway should register auth-service route matching /api/v1/auth/**")
    void shouldRegisterAuthRoutes() {
        assertThat(gatewayProperties.getRoutes()).isNotEmpty();
        assertThat(gatewayProperties.getRoutes())
                .extracting("id")
                .contains("auth-service-api");

        var routes = routeLocator.getRoutes().collectList().block();
        assertThat(routes).isNotNull();
        assertThat(routes).anyMatch(r -> "auth-service-api".equals(r.getId()));
    }

    @Test
    @DisplayName("Gateway should configure global CORS for Next.js frontend")
    void shouldConfigureGlobalCors() {
        var corsConfigs = globalCorsProperties.getCorsConfigurations();
        assertThat(corsConfigs).containsKey("/**");

        var cors = corsConfigs.get("/**");
        assertThat(cors.getAllowedOrigins()).contains("http://localhost:3000", "http://127.0.0.1:3000");
        assertThat(cors.getAllowedMethods()).contains("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS");
        assertThat(cors.getAllowCredentials()).isTrue();
        assertThat(cors.getMaxAge()).isEqualTo(3600L);
    }
}
