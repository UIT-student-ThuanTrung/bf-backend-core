package com.bf.catalog.security;

import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/** Catalog-owned tenant-only service read for Recipe product references. */
@Configuration(proxyBeanMethods = false)
@SecurityScheme(name = "recipeProductReferenceService", type = SecuritySchemeType.HTTP,
        scheme = "bearer", bearerFormat = "opaque",
        description = "Provisioned Recipe service credential with Catalog product-reference action and tenant grant")
public class RecipeProductReferenceSecurityConfig {
    public static final String ROOT = "/internal/catalog/v1/recipe-product-reference";
    public static final String ACTION = "CATALOG_RECIPE_PRODUCT_REFERENCE_READ";
    private static final String PROVIDER = "catalog-service";
    private static final String CALLER = "recipe-service";
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private final String registry;
    private final String environment;
    private final boolean localQa;

    public record ServicePrincipal(String serviceId, UUID tenantId, String credentialId, String grantRevision) {}

    public RecipeProductReferenceSecurityConfig(
            @Value("${bf.service-trust.recipe-product-reference.grants-file:}") String registry,
            @Value("${bf.service-trust.environment:}") String environment,
            @Value("${bf.service-trust.allow-loopback-http:false}") boolean localQa) {
        this.registry = registry;
        this.environment = environment;
        this.localQa = localQa;
    }

    @Bean
    @Order(-9)
    SecurityFilterChain recipeProductReferenceChain(HttpSecurity http) throws Exception {
        http.securityMatcher(request -> request.getRequestURI().equals(ROOT)
                        || request.getRequestURI().startsWith(ROOT + "/"))
                .csrf(csrf -> csrf.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(access -> access.anyRequest().authenticated())
                .exceptionHandling(errors -> errors.authenticationEntryPoint((q, r, e) -> error(r, 401, "SERVICE_AUTH_REQUIRED"))
                        .accessDeniedHandler((q, r, e) -> error(r, 403, "SERVICE_SCOPE_FORBIDDEN")))
                .addFilterBefore(new OncePerRequestFilter() {
                    @Override
                    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                                    FilterChain chain) throws ServletException, IOException {
                        SecurityContextHolder.clearContext();
                        TenantContextHolder.clear();
                        try {
                            authenticate(request);
                            chain.doFilter(request, response);
                        } catch (TrustFailure failure) {
                            error(response, failure.status, failure.code);
                        } finally {
                            SecurityContextHolder.clearContext();
                            TenantContextHolder.clear();
                        }
                    }
                }, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    private void authenticate(HttpServletRequest request) {
        try {
            if (!"GET".equals(request.getMethod()) || !request.getRequestURI().matches(
                    "^/internal/catalog/v1/recipe-product-reference/[0-9a-fA-F-]{36}$")) {
                throw new TrustFailure(403, "PURPOSE_FORBIDDEN");
            }
            boolean qa = localQa && "isolated-qa".equals(environment)
                    && System.getenv("BF_QA_RUN_ID") != null
                    && System.getenv("BF_QA_RUN_ID").matches("[a-f0-9]{32}")
                    && InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()
                    && Set.of("127.0.0.1", "localhost", "::1", "[::1]").contains(request.getServerName());
            if (!request.isSecure() && !qa) throw new TrustFailure(503, "SERVICE_TRUST_UNAVAILABLE");
            for (String forbidden : List.of("X-Internal-Secret", "X-User-Id", "X-User-Role", "X-Branch-Id",
                    "X-BF-Delegated-Token")) {
                if (request.getHeader(forbidden) != null) throw new TrustFailure(401, "SERVICE_AUTH_REQUIRED");
            }
            String authorization = single(request, "Authorization");
            if (!authorization.startsWith("Bearer ") || authorization.substring(7).isBlank())
                throw new TrustFailure(401, "SERVICE_AUTH_REQUIRED");
            String bearer = authorization.substring(7);
            if (!bearer.matches("[A-Za-z0-9_-]{43}")) throw new TrustFailure(401, "SERVICE_AUTH_REQUIRED");
            UUID tenant = uuid(single(request, "X-Tenant-Id"));
            uuid(single(request, "X-Request-Id"));

            JsonNode bundle = loadRegistry();
            Instant now = Instant.now();
            String fingerprint = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(bearer.getBytes(StandardCharsets.US_ASCII)));
            JsonNode matched = null;
            Set<String> ids = new HashSet<>(), verifiers = new HashSet<>();
            List<JsonNode> active = new ArrayList<>();
            for (JsonNode grant : bundle.path("grants")) {
                String id = grant.path("credentialId").asText();
                String verifier = grant.path("verifier").asText();
                Instant notBefore = Instant.parse(grant.path("notBefore").asText());
                Instant expiresAt = Instant.parse(grant.path("expiresAt").asText());
                if (id.isBlank() || !ids.add(id) || !verifiers.add(verifier)
                        || !verifier.matches("[a-f0-9]{64}") || !expiresAt.isAfter(notBefore)
                        || Duration.between(notBefore, expiresAt).compareTo(Duration.ofDays(30)) > 0
                        || grant.path("serviceId").asText().isBlank()
                        || !PROVIDER.equals(grant.path("audience").asText())
                        || !environment.equals(grant.path("environment").asText())
                        || !validActions(grant.path("actions"))
                        || !validTenantScopes(grant.path("allowedScopes"))
                        || grant.path("grantRevision").asText().isBlank()) {
                    throw new TrustFailure(503, "SERVICE_TRUST_UNAVAILABLE");
                }
                if (grant.path("enabled").asBoolean(false) && !now.isBefore(notBefore) && now.isBefore(expiresAt)) {
                    active.add(grant);
                }
                if (MessageDigest.isEqual(fingerprint.getBytes(StandardCharsets.US_ASCII),
                        verifier.getBytes(StandardCharsets.US_ASCII))) matched = grant;
            }
            for (int i = 0; i < active.size(); i++) for (int j = i + 1; j < active.size(); j++) {
                JsonNode first = active.get(i), second = active.get(j);
                if (!first.path("serviceId").asText().equals(second.path("serviceId").asText())
                        || Collections.disjoint(authority(first), authority(second))) continue;
                Instant start = max(Instant.parse(first.path("notBefore").asText()), Instant.parse(second.path("notBefore").asText()));
                Instant end = min(Instant.parse(first.path("expiresAt").asText()), Instant.parse(second.path("expiresAt").asText()));
                if (Duration.between(start, end).compareTo(Duration.ofHours(24)) > 0)
                    throw new TrustFailure(503, "SERVICE_TRUST_UNAVAILABLE");
            }
            if (matched == null || !matched.path("enabled").asBoolean(false)
                    || now.isBefore(Instant.parse(matched.path("notBefore").asText()))
                    || !now.isBefore(Instant.parse(matched.path("expiresAt").asText()))) {
                throw new TrustFailure(401, "SERVICE_AUTH_REQUIRED");
            }
            if (!CALLER.equals(matched.path("serviceId").asText())
                    || !PROVIDER.equals(matched.path("audience").asText())
                    || !environment.equals(matched.path("environment").asText())
                    || matched.path("actions").size() != 1
                    || !ACTION.equals(matched.path("actions").get(0).asText())) {
                throw new TrustFailure(403, "PURPOSE_FORBIDDEN");
            }
            if (!tenantScopes(matched).contains(tenant.toString())) {
                throw new TrustFailure(403, "SERVICE_SCOPE_FORBIDDEN");
            }
            var principal = new ServicePrincipal(CALLER, tenant, matched.path("credentialId").asText(),
                    matched.path("grantRevision").asText());
            TenantContextHolder.setTenantId(tenant);
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    principal, null, List.of(new SimpleGrantedAuthority(ACTION))));
        } catch (TrustFailure failure) {
            SecurityContextHolder.clearContext();
            TenantContextHolder.clear();
            throw failure;
        } catch (Exception failure) {
            SecurityContextHolder.clearContext();
            TenantContextHolder.clear();
            throw new TrustFailure(503, "SERVICE_TRUST_UNAVAILABLE");
        }
    }

    private static boolean validTenantScopes(JsonNode scopes) {
        if (!scopes.isArray() || scopes.isEmpty()) return false;
        Set<String> tenants = new HashSet<>();
        try {
            for (JsonNode scope : scopes) {
                if (!"TENANT_ONLY".equals(scope.path("scopeType").asText())
                        || !tenants.add(uuid(scope.path("tenantId").asText()).toString())
                        || scope.has("branchId")) return false;
            }
            return true;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static boolean validActions(JsonNode actions) {
        if (!actions.isArray() || actions.isEmpty()) return false;
        Set<String> distinct = new HashSet<>();
        for (JsonNode action : actions) {
            if (!action.isTextual() || action.asText().isBlank() || !distinct.add(action.asText())) return false;
        }
        return true;
    }

    private static Set<String> authority(JsonNode grant) {
        var result = new HashSet<String>();
        for (JsonNode action : grant.path("actions")) {
            for (String tenant : tenantScopes(grant)) result.add(action.asText() + ":" + tenant);
        }
        return result;
    }

    private static Set<String> tenantScopes(JsonNode grant) {
        var tenants = new HashSet<String>();
        grant.path("allowedScopes").forEach(scope -> tenants.add(scope.path("tenantId").asText()));
        return tenants;
    }

    private JsonNode loadRegistry() throws IOException {
        if (registry.isBlank() || environment.isBlank()) throw new TrustFailure(503, "SERVICE_TRUST_UNAVAILABLE");
        Path path = Path.of(registry);
        if (Files.size(path) > 1048576) throw new TrustFailure(503, "SERVICE_TRUST_UNAVAILABLE");
        JsonNode bundle = JSON.readTree(Files.readString(path));
        Instant now = Instant.now(), validUntil = Instant.parse(bundle.path("validUntil").asText());
        if (bundle.path("schemaVersion").asInt() != 1 || !bundle.path("grants").isArray()
                || !now.isBefore(validUntil) || validUntil.isAfter(now.plus(Duration.ofMinutes(5)))) {
            throw new TrustFailure(503, "SERVICE_TRUST_UNAVAILABLE");
        }
        return bundle;
    }

    public static ServicePrincipal require() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof ServicePrincipal principal)
                || !authentication.getAuthorities().contains(new SimpleGrantedAuthority(ACTION))) {
            throw new TrustFailure(403, "PURPOSE_FORBIDDEN");
        }
        return principal;
    }

    private static UUID uuid(String value) {
        try {
            UUID parsed = UUID.fromString(value);
            if (!parsed.toString().equals(value)) throw new IllegalArgumentException();
            return parsed;
        } catch (Exception failure) {
            throw new TrustFailure(400, "INVALID_SCOPE");
        }
    }

    private static String single(HttpServletRequest request, String name) {
        var values = Collections.list(request.getHeaders(name));
        if (values.size() != 1 || values.getFirst().isBlank()) throw new TrustFailure(401, "SERVICE_AUTH_REQUIRED");
        return values.getFirst();
    }

    private static Instant max(Instant first, Instant second) { return first.isAfter(second) ? first : second; }
    private static Instant min(Instant first, Instant second) { return first.isBefore(second) ? first : second; }

    private static void error(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        JSON.writeValue(response.getOutputStream(), ApiResponse.error(status, "Recipe product reference request rejected",
                java.util.Map.of("errorCode", code)));
    }

    private static final class TrustFailure extends RuntimeException {
        private final int status;
        private final String code;
        private TrustFailure(int status, String code) { this.status = status; this.code = code; }
    }
}
