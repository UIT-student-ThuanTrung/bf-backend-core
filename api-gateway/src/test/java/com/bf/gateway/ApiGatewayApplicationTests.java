package com.bf.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.config.GlobalCorsProperties;
import org.springframework.cloud.gateway.route.RouteLocator;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

@SpringBootTest
class ApiGatewayApplicationTests {

    @Autowired private RouteLocator routeLocator;

    @Autowired private GatewayProperties gatewayProperties;

    @Autowired private GlobalCorsProperties globalCorsProperties;

    @Test
    @DisplayName("Application context should load and routeLocator should be registered")
    void contextLoads() {
        assertThat(routeLocator).isNotNull();
    }

    @Test
    @DisplayName("Gateway should register auth-service route matching /api/v1/auth/**")
    void shouldRegisterAuthRoutes() {
        assertThat(gatewayProperties.getRoutes()).isNotEmpty();
        assertThat(gatewayProperties.getRoutes()).extracting("id").contains("auth-service-api");

        var routes = routeLocator.getRoutes().collectList().block();
        assertThat(routes).isNotNull();
        assertThat(routes).anyMatch(r -> "auth-service-api".equals(r.getId()));
    }

    @Test
    void shouldResolveDefaultProviderUrisAndRecordEffectiveRoutes() throws IOException {
        Map<String, Integer> ports =
                Map.of(
                        "inventory",
                        8089,
                        "catalog",
                        8081,
                        "order",
                        8082,
                        "auth",
                        8083,
                        "recipe",
                        8084,
                        "table",
                        8085,
                        "kitchen",
                        8086,
                        "cashflow",
                        8087,
                        "ai",
                        8093);
        var routes = routeLocator.getRoutes().collectList().block(Duration.ofSeconds(10));
        assertThat(routes).isNotNull();
        assertThat(routes).extracting(route -> route.getId()).doesNotHaveDuplicates();
        assertThat(routes).hasSize(19);
        assertThat(routes.stream().map(route -> route.getId()).distinct().toList()).hasSize(19);
        for (var route : routes) {
            String owner = route.getId().substring(0, route.getId().indexOf('-'));
            assertThat(route.getUri().getHost()).isEqualTo("localhost");
            assertThat(route.getUri().getPort()).isEqualTo(ports.get(owner));
            assertThat(route.getUri().getScheme())
                    .isEqualTo(route.getId().endsWith("-ws") ? "ws" : "http");
            assertThat(route.getOrder()).isZero();
            boolean recipeWorkspace =
                    route.getId().equals("catalog-service-api")
                            || route.getId().equals("recipe-service-api");
            assertThat(route.getFilters())
                    .hasSize(route.getId().endsWith("-docs") || recipeWorkspace ? 1 : 0);
            if (recipeWorkspace) {
                var configured =
                        gatewayProperties.getRoutes().stream()
                                .filter(definition -> definition.getId().equals(route.getId()))
                                .findFirst()
                                .orElseThrow()
                                .getFilters();
                assertThat(configured).hasSize(1);
                assertThat(configured.getFirst().getName()).isEqualTo("DedupeResponseHeader");
                assertThat(configured.getFirst().getArgs().values())
                        .containsExactlyInAnyOrder(
                                "Access-Control-Allow-Origin Access-Control-Allow-Credentials",
                                "RETAIN_UNIQUE");
            }
        }
        var target = Path.of("build/ar31-29/effective-defaults.txt");
        Files.createDirectories(target.getParent());
        Files.write(
                target,
                routes.stream()
                        .map(
                                route ->
                                        route.getId()
                                                + " | "
                                                + route.getUri()
                                                + " | order="
                                                + route.getOrder()
                                                + " | "
                                                + route.getPredicate()
                                                + " | "
                                                + route.getFilters())
                        .toList());
    }

    @Test
    @DisplayName("Gateway should configure global CORS for Next.js frontend")
    void shouldConfigureGlobalCors() {
        var corsConfigs = globalCorsProperties.getCorsConfigurations();
        assertThat(corsConfigs).containsKey("/**");

        var cors = corsConfigs.get("/**");
        assertThat(cors.getAllowedOrigins())
                .contains("http://localhost:3000", "http://127.0.0.1:3000");
        assertThat(cors.getAllowedMethods())
                .contains("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS");
        assertThat(cors.getAllowCredentials()).isTrue();
        assertThat(cors.getMaxAge()).isEqualTo(3600L);
    }
}
