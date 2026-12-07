package com.bf.kitchen.security;

import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.BranchServiceCredentialRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/** D01 service-only ingress. Registry contains verifiers, never bearer material. */
@Configuration(proxyBeanMethods = false)
@SecurityScheme(name = "orderRoutingService", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "opaque",
        description = "Provisioned Order service credential; provider/action/tenant/branch grant required. HTTPS in production.")
public class OrderRoutingSecurityConfig {
    private static final String PROVIDER = "kitchen-service";
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private final BranchServiceCredentialRegistry credentials;

    private final String environment;

    private final boolean localQa;

    public record ServicePrincipal(String serviceId, UUID tenantId, UUID branchId,
                                   String credentialId, Set<String> actions) {}

    public OrderRoutingSecurityConfig(
            @Value("${bf.service-trust.grants-file:}") String registry,
            @Value("${bf.service-trust.environment:}") String environment,
            @Value("${bf.service-trust.allow-loopback-http:false}") boolean localQa) {
        this.credentials = new BranchServiceCredentialRegistry(registry, environment, PROVIDER);
        this.environment = environment;
        this.localQa = localQa;
    }

    @Bean
    @Order(-10)
    SecurityFilterChain kitchenOrderServiceChain(HttpSecurity http) throws Exception {
        http.securityMatcher(this::matches)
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
                        } catch (TrustFailure failure) {
                            error(response, failure.status, failure.code);
                            return;
                        }
                        try {
                            chain.doFilter(request, response);
                        } finally {
                            SecurityContextHolder.clearContext();
                            TenantContextHolder.clear();
                        }
                    }
                }, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    private boolean matches(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/internal/v2/kitchen/")
                || ((path.equals("/internal/kitchen/receive") || path.equals("/internal/kitchen/receive-takeaway"))
                    && request.getHeader("Authorization") != null);
    }

    private static String operation(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod())) {
            throw new TrustFailure(403, "PURPOSE_FORBIDDEN");
        }
        return switch (request.getRequestURI()) {
            case "/internal/v2/kitchen/route-items" -> "KITCHEN_ROUTE_RESOLVE";
            case "/internal/kitchen/receive" -> "KITCHEN_TICKET_RECEIVE_DINE_IN";
            case "/internal/kitchen/receive-takeaway" -> "KITCHEN_TICKET_RECEIVE_TAKEAWAY";
            default -> throw new TrustFailure(403, "PURPOSE_FORBIDDEN");
        };
    }

    private void authenticate(HttpServletRequest request) {
        try {
            boolean qa = localQa && "isolated-qa".equals(environment) && System.getenv("BF_QA_RUN_ID") != null
                    && System.getenv("BF_QA_RUN_ID").matches("[a-f0-9]{32}")
                    && InetAddress.getByName(request.getRemoteAddr()).isLoopbackAddress()
                    && Set.of("127.0.0.1", "localhost", "::1", "[::1]").contains(request.getServerName());
            if (!request.isSecure() && !qa) {
                throw new TrustFailure(503, "SERVICE_TRUST_UNAVAILABLE");
            }
            for (String forbidden : List.of("X-Internal-Secret", "X-User-Id", "X-User-Role", "X-BF-Delegated-Token")) {
                if (request.getHeader(forbidden) != null) {
                    throw new TrustFailure(401, "SERVICE_AUTH_REQUIRED");
                }
            }
            String authorization = single(request, "Authorization");
            if (!authorization.startsWith("Bearer ") || authorization.substring(7).isBlank()) {
                throw new TrustFailure(401, "SERVICE_AUTH_REQUIRED");
            }
            String bearer = authorization.substring(7);
            // 32-byte random base64url bearer (without padding), never a stored verifier.
            if (!bearer.matches("[A-Za-z0-9_-]{43}")) {
                throw new TrustFailure(401, "SERVICE_AUTH_REQUIRED");
            }
            String action = operation(request);
            var credential = credentials.findActiveCredential(bearer)
                    .orElseThrow(() -> new TrustFailure(401, "SERVICE_AUTH_REQUIRED"));
            String expectedService = "order-service";
            if (!expectedService.equals(credential.serviceId()) || !credential.actions().contains(action)) {
                throw new TrustFailure(403, "PURPOSE_FORBIDDEN");
            }
            UUID tenant = uuid(single(request, "X-Tenant-Id"));
            UUID branch = uuid(single(request, "X-Branch-Id"));
            if (!credential.permits(tenant, branch)) {
                throw new TrustFailure(403, "SERVICE_SCOPE_FORBIDDEN");
            }
            var principal = new ServicePrincipal(expectedService, tenant, branch,
                    credential.id(), credential.actions());
            TenantContextHolder.setTenantId(tenant);
            TenantContextHolder.setBranchId(branch);
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null,
                    List.of(new SimpleGrantedAuthority(action))));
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

    public static ServicePrincipal require(String action) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof ServicePrincipal principal)
                || !principal.actions().contains(action)) {
            throw new TrustFailure(403, "PURPOSE_FORBIDDEN");
        }
        return principal;
    }

    private static UUID uuid(String value) {
        try {
            UUID parsed = UUID.fromString(value);
            if (!parsed.toString().equals(value)) {
                throw new IllegalArgumentException();
            }
            return parsed;
        } catch (IllegalArgumentException failure) {
            throw new TrustFailure(400, "INVALID_SCOPE");
        }
    }

    private static String single(HttpServletRequest request, String name) {
        var values = Collections.list(request.getHeaders(name));
        if (values.size() != 1 || values.getFirst().isBlank()) {
            throw new TrustFailure(401, "SERVICE_AUTH_REQUIRED");
        }
        return values.getFirst();
    }

    private static void error(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        JSON.writeValue(response.getOutputStream(), ApiResponse.error(status, "Service request rejected", Map.of("errorCode", code)));
    }

    public static final class TrustFailure extends RuntimeException {
        private final int status;

        private final String code;

        TrustFailure(int status, String code) {
            super(code);
            this.status = status;
            this.code = code;
        }
    }
}
