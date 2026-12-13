package com.bf.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.bf.gateway.ratelimit.RedisTokenBucketRateLimiter;
import com.bf.gateway.ratelimit.RedisTokenBucketRateLimiter.RateLimitResult;
import com.bf.gateway.security.AccessVerificationClient;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Real Gateway HTTP; owned Catalog protocol fixture reproduces its existing CorsFilter headers. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"gateway.auth.enabled=true", "gateway.internal-secret=cors-test-only-secret"})
class CatalogBrowserCorsTest {
    static final String ORIGIN = "http://localhost:3000";
    static final DisposableServer CATALOG =
            HttpServer.create()
                    .host("127.0.0.1")
                    .port(0)
                    .handle(
                            (request, response) ->
                                    response.header(
                                                    "Access-Control-Allow-Origin",
                                                    request.uri().endsWith("conflict")
                                                            ? "https://other.invalid"
                                                            : ORIGIN)
                                            .header("Access-Control-Allow-Credentials", "true")
                                            .header("X-Owned-Catalog", "true")
                                            .sendString(Mono.just("catalog-response")))
                    .bindNow();
    @LocalServerPort int port;
    @MockitoBean ReactiveJwtDecoder decoder;
    @MockitoBean AccessVerificationClient verification;
    @MockitoBean RedisTokenBucketRateLimiter limiter;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("CATALOG_SERVICE_URL", () -> "http://127.0.0.1:" + CATALOG.port());
        registry.add("RECIPE_SERVICE_URL", () -> "http://127.0.0.1:" + CATALOG.port());
    }

    @BeforeEach
    void configureOwnedIdentityFixture() {
        when(limiter.isAllowed(anyString()))
                .thenReturn(Mono.just(new RateLimitResult(true, 10000, 10000, 10000)));
        when(decoder.decode(anyString()))
                .thenReturn(
                        Mono.just(
                                Jwt.withTokenValue("cors-test-only-token")
                                        .header("alg", "RS256")
                                        .subject("cors-test-user")
                                        .claim("tenant_id", "11111111-1111-4111-8111-111111111111")
                                        .claim("branch_id", "22222222-2222-4222-8222-222222222222")
                                        .claim("role", "TENANT_ADMIN")
                                        .issuedAt(Instant.now())
                                        .expiresAt(Instant.now().plusSeconds(120))
                                        .build()));
        when(verification.verifyUntil(anyString(), anyString(), anyString()))
                .thenAnswer(call -> Mono.just(System.nanoTime() + TimeUnit.SECONDS.toNanos(5)));
    }

    @AfterAll
    static void cleanupOwnedUpstream() {
        CATALOG.disposeNow();
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Test
    void allowedOriginReceivesExactlyOneOriginAndCredentialHeader() {
        client().get()
                .uri("/api/v1/products")
                .header("Origin", ORIGIN)
                .header("Authorization", "Bearer cors-test-only-token")
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .valueEquals("X-Owned-Catalog", "true")
                .expectHeader()
                .values(
                        "Access-Control-Allow-Origin",
                        values -> assertThat(values).containsExactly(ORIGIN))
                .expectHeader()
                .values(
                        "Access-Control-Allow-Credentials",
                        values -> assertThat(values).containsExactly("true"))
                .expectBody(String.class)
                .isEqualTo("catalog-response");
    }

    @Test
    void recipeReadAndPublishReceiveExactlyOneCorsHeader() {
        for (var method : List.of(HttpMethod.GET, HttpMethod.POST)) {
            client().method(method)
                    .uri(
                            "/api/v1/recipes/owners/PRODUCT_VARIANT/22222222-2222-4222-8222-222222222222/versions")
                    .header("Origin", ORIGIN)
                    .header("Authorization", "Bearer cors-test-only-token")
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectHeader()
                    .values(
                            "Access-Control-Allow-Origin",
                            values -> assertThat(values).containsExactly(ORIGIN))
                    .expectHeader()
                    .values(
                            "Access-Control-Allow-Credentials",
                            values -> assertThat(values).containsExactly("true"));
        }
    }

    @Test
    void deduplicationDoesNotAllowUnapprovedOriginsOrUnauthenticatedReads() {
        client().get()
                .uri("/api/v1/products")
                .header("Origin", "https://unapproved.invalid")
                .header("Authorization", "Bearer cors-test-only-token")
                .exchange()
                .expectStatus()
                .isForbidden()
                .expectHeader()
                .doesNotExist("X-Owned-Catalog");
        client().get()
                .uri("/api/v1/products")
                .header("Origin", ORIGIN)
                .exchange()
                .expectStatus()
                .isUnauthorized()
                .expectHeader()
                .doesNotExist("X-Owned-Catalog");
        client().options()
                .uri("/api/v1/products")
                .header("Origin", ORIGIN)
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "authorization")
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .valueEquals("Access-Control-Allow-Origin", ORIGIN)
                .expectHeader()
                .doesNotExist("X-Owned-Catalog");
    }

    @Test
    void conflictingUpstreamOriginIsNotRewrittenIntoAnAllowedOrigin() {
        client().get()
                .uri("/api/v1/products/conflict")
                .header("Origin", ORIGIN)
                .header("Authorization", "Bearer cors-test-only-token")
                .exchange()
                .expectStatus()
                .isOk()
                .expectHeader()
                .values(
                        "Access-Control-Allow-Origin",
                        values ->
                                assertThat(values)
                                        .containsExactlyInAnyOrder(
                                                ORIGIN, "https://other.invalid"));
    }
}
