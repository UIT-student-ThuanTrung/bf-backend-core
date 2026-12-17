package com.bf.order.security;

import com.bf.common.dto.ApiResponse;
import com.bf.order.context.OrderScopeContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

@Configuration
@EnableMethodSecurity
public class OrderSecurity {

    @Bean
    SecurityFilterChain orderChain(
            HttpSecurity http, @Value("${order.gateway-secret}") String secret) throws Exception {
        if (secret == null || secret.isBlank()) {
            throw new IllegalArgumentException("Order gateway credential required");
        }
        http.csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(c -> c.disable())
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/orders/guest-entry").permitAll()
                        .requestMatchers("/api/v1/orders/guest-tables/**").hasRole("CASHIER")
                        .requestMatchers("/internal/v1/orders/**").hasRole("INTERNAL")
                        .requestMatchers("/internal", "/internal/**").denyAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/orders/*/contact")
                                .hasAnyRole("CASHIER", "MANAGER", "OWNER")
                        .requestMatchers("/api/v1/orders/*/contact").hasAnyRole("CASHIER", "MANAGER")
                        .requestMatchers("/api/v1/orders/*/pay").hasAnyRole("CASHIER", "MANAGER", "OWNER")
                        // UC-13 cancellation is distinct from removing an unsent draft item.
                        .requestMatchers("/api/v1/orders/*/items/*/cancel")
                                .hasAnyRole("CASHIER", "MANAGER", "OWNER")
                        .requestMatchers("/api/v1/orders/*/refund").hasAnyRole("MANAGER", "OWNER")
                        .requestMatchers("/api/v1/orders/*/demo-discounts")
                                .hasAnyRole("CASHIER", "MANAGER", "OWNER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/orders/*/discount-approvers")
                                .hasAnyRole("CASHIER", "MANAGER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/orders/*/discount-approval")
                                .hasAnyRole("CASHIER", "MANAGER")
                        .requestMatchers("/api/v1/orders/*/discounts").hasAnyRole("CASHIER", "MANAGER", "OWNER")
                        .requestMatchers("/api/v1/orders/*/service-fee").hasAnyRole("CASHIER", "MANAGER", "OWNER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/orders/cancellations",
                                "/api/v1/orders/owner-activity", "/api/v1/orders/sales-report")
                                .hasRole("OWNER")
                        .requestMatchers("/api/v1/orders", "/api/v1/orders/**")
                                .hasAnyRole("OWNER", "MANAGER", "CASHIER", "WAITER")
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((q, r, x) -> error(r, 401))
                        .accessDeniedHandler((q, r, x) -> error(r, 403)))
                .addFilterBefore(new IdentityFilter(secret), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    static void error(HttpServletResponse response, int status) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        JsonMapper.builder()
                .findAndAddModules()
                .build()
                .writeValue(
                        response.getOutputStream(),
                        ApiResponse.error(
                                status,
                                "Access denied",
                                Map.of("errorCode", status == 401 ? "UNAUTHENTICATED" : "FORBIDDEN")));
    }

    /** Exists only inside the SecurityFilterChain, never double-registered as a servlet filter. */
    static final class IdentityFilter extends OncePerRequestFilter {
        private final byte[] secret;

        IdentityFilter(String secret) {
            this.secret = secret.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        protected void doFilterInternal(
                HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            OrderScopeContext.clear();
            SecurityContextHolder.clearContext();
            String requestId = UUID.randomUUID().toString();
            MDC.put("requestId", requestId);
            response.setHeader("X-Request-Id", requestId);
            try {
                if (request.getMethod().equals("GET")
                        && (request.getRequestURI().equals("/v3/api-docs")
                        || request.getRequestURI().startsWith("/v3/api-docs/"))) {
                    chain.doFilter(request, response);
                    return;
                }
                String supplied = request.getHeader("X-Internal-Secret");
                if (supplied == null
                        || !MessageDigest.isEqual(secret, supplied.getBytes(StandardCharsets.UTF_8))) {
                    error(response, 401);
                    return;
                }

                if ("POST".equals(request.getMethod())
                        && "/api/v1/orders/guest-entry".equals(request.getRequestURI())) {
                    chain.doFilter(request, response);
                    return;
                }
                String path = request.getServletPath();
                if (path == null || path.isEmpty()) {
                    String uri = request.getRequestURI();
                    String contextPath = request.getContextPath();
                    path = (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath))
                            ? uri.substring(contextPath.length())
                            : uri;
                }

                if (path.equals("/internal/v1/orders") || path.startsWith("/internal/v1/orders/")) {
                    TenantBranchScope internalScope;
                    try {
                        internalScope = new TenantBranchScope(
                                OrderScope.uuid(request.getHeader("X-Tenant-Id")),
                                OrderScope.uuid(request.getHeader("X-Branch-Id")));
                    } catch (IllegalArgumentException | NullPointerException ex) {
                        error(response, 401);
                        return;
                    }
                    try {
                        OrderScopeContext.callInternal(internalScope, () -> {
                            var auth = new UsernamePasswordAuthenticationToken(
                                    internalScope,
                                    null,
                                    List.of(new SimpleGrantedAuthority("ROLE_INTERNAL")));
                            SecurityContextHolder.getContext().setAuthentication(auth);
                            try {
                                chain.doFilter(request, response);
                            } catch (IOException | ServletException ex) {
                                throw new FilterFailure(ex);
                            }
                            return null;
                        });
                    } catch (FilterFailure ex) {
                        if (ex.getCause() instanceof IOException io) {
                            throw io;
                        }
                        throw (ServletException) ex.getCause();
                    }
                    return;
                }

                OrderScope scope;
                try {
                    scope = new OrderScope(
                            OrderScope.uuid(request.getHeader("X-Tenant-Id")),
                            OrderScope.uuid(request.getHeader("X-Branch-Id")),
                            OrderScope.uuid(request.getHeader("X-User-Id")),
                            OrderScope.Role.valueOf(request.getHeader("X-User-Role")));
                } catch (IllegalArgumentException | NullPointerException ex) {
                    error(response, 401);
                    return;
                }
                if (path.equals("/internal") || path.startsWith("/internal/")) {
                    error(response, 403);
                    return;
                }
                try {
                    OrderScopeContext.call(scope, () -> {
                        var auth = new UsernamePasswordAuthenticationToken(
                                scope,
                                null,
                                List.of(new SimpleGrantedAuthority("ROLE_" + scope.role().name())));
                        SecurityContextHolder.getContext().setAuthentication(auth);
                        try {
                            chain.doFilter(request, response);
                        } catch (IOException | ServletException ex) {
                            throw new FilterFailure(ex);
                        }
                        return null;
                    });
                } catch (FilterFailure ex) {
                    if (ex.getCause() instanceof IOException io) {
                        throw io;
                    }
                    throw (ServletException) ex.getCause();
                }
            } finally {
                OrderScopeContext.clear();
                SecurityContextHolder.clearContext();
                MDC.remove("requestId");
            }
        }
    }

    private static final class FilterFailure extends RuntimeException {
        FilterFailure(Exception cause) {
            super(cause);
        }
    }
}
