package com.bf.cashflow;

import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.InternalAuthFilter;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Configuration
public class CashflowSecurity {
    private static final Set<String> SHIFT_READ_ROLES =
            Set.of("ROLE_OWNER", "ROLE_MANAGER", "ROLE_CASHIER", "ROLE_WAITER");
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Bean
    SecurityFilterChain cashflowChain(
            HttpSecurity http,
            InternalAuthFilter internalAuthFilter,
            @Value(
                            "${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}")
                    String gatewaySecret)
            throws Exception {
        return http.csrf(c -> c.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        a ->
                                a.requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs/**")
                                        .permitAll()
                                        .requestMatchers("/error")
                                        .permitAll()
                                        .requestMatchers(
                                                HttpMethod.POST,
                                                "/internal/receipt-expenses",
                                                "/internal/cashflow/**")
                                        .permitAll()
                                        .requestMatchers(
                                                HttpMethod.GET, "/api/v1/cashbook/order-counters")
                                        .access(
                                                (authentication, request) ->
                                                        new AuthorizationDecision(
                                                                canReadShift(
                                                                        authentication.get(),
                                                                        request.getRequest(),
                                                                        gatewaySecret)))
                                        .requestMatchers(
                                                "/api/v1/cashbook/counter",
                                                "/api/v1/cashbook/counter/**")
                                        .access(
                                                (authentication, request) ->
                                                        new AuthorizationDecision(
                                                                canReadShift(
                                                                                authentication
                                                                                        .get(),
                                                                                request
                                                                                        .getRequest(),
                                                                                gatewaySecret)
                                                                        && authentication
                                                                                .get()
                                                                                .getAuthorities()
                                                                                .stream()
                                                                                .anyMatch(
                                                                                        grant ->
                                                                                                "ROLE_CASHIER"
                                                                                                        .equals(
                                                                                                                grant
                                                                                                                        .getAuthority()))))
                                        .requestMatchers("/api/v1/cashbook/**")
                                        .access(
                                                (authentication, request) ->
                                                        new AuthorizationDecision(
                                                                canReadShift(
                                                                                authentication
                                                                                        .get(),
                                                                                request
                                                                                        .getRequest(),
                                                                                gatewaySecret)
                                                                        && authentication
                                                                                .get()
                                                                                .getAuthorities()
                                                                                .stream()
                                                                                .anyMatch(
                                                                                        authority ->
                                                                                                Set
                                                                                                        .of(
                                                                                                                "ROLE_OWNER",
                                                                                                                "ROLE_MANAGER")
                                                                                                        .contains(
                                                                                                                authority
                                                                                                                        .getAuthority()))))
                                        .requestMatchers(HttpMethod.GET, "/api/v1/shifts/current")
                                        .access(
                                                (authentication, request) ->
                                                        new AuthorizationDecision(
                                                                canReadShift(
                                                                        authentication.get(),
                                                                        request.getRequest(),
                                                                        gatewaySecret)))
                                        .requestMatchers(HttpMethod.HEAD, "/api/v1/shifts/current")
                                        .access(
                                                (authentication, request) ->
                                                        new AuthorizationDecision(
                                                                canReadShift(
                                                                        authentication.get(),
                                                                        request.getRequest(),
                                                                        gatewaySecret)))
                                        // Explicit Batch C policy: read permission never gives
                                        // WAITER open/close authority.
                                        // Keep the existing policy for other mutation callers; do
                                        // not invent new write roles.
                                        .requestMatchers(
                                                HttpMethod.POST,
                                                "/api/v1/shifts/open",
                                                "/api/v1/shifts/*/close")
                                        .access(
                                                (authentication, request) ->
                                                        new AuthorizationDecision(
                                                                authentication
                                                                        .get()
                                                                        .getAuthorities()
                                                                        .stream()
                                                                        .noneMatch(
                                                                                authority ->
                                                                                        "ROLE_WAITER"
                                                                                                .equals(
                                                                                                        authority
                                                                                                                .getAuthority()))))
                                        .requestMatchers("/api/v1/shifts/**")
                                        .permitAll()
                                        .anyRequest()
                                        .denyAll())
                .exceptionHandling(
                        e ->
                                e.authenticationEntryPoint(
                                                (request, response, failure) -> {
                                                    response.setStatus(401);
                                                    response.setContentType(
                                                            MediaType.APPLICATION_JSON_VALUE);
                                                    json.writeValue(
                                                            response.getOutputStream(),
                                                            ApiResponse.error(401, "Unauthorized"));
                                                })
                                        .accessDeniedHandler(
                                                (request, response, failure) -> {
                                                    response.setStatus(403);
                                                    response.setContentType(
                                                            MediaType.APPLICATION_JSON_VALUE);
                                                    json.writeValue(
                                                            response.getOutputStream(),
                                                            ApiResponse.error(
                                                                    403, "Access denied"));
                                                }))
                .addFilterBefore(internalAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    @Bean
    FilterRegistrationBean<InternalAuthFilter> internalAuthFilterRegistration(
            InternalAuthFilter filter) {
        var registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    private static boolean canReadShift(
            Authentication authentication, HttpServletRequest request, String gatewaySecret) {
        if (gatewaySecret == null
                || gatewaySecret.isBlank()
                || authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken
                || TenantContextHolder.isSystemScope()) {
            return false;
        }
        if (authentication.getAuthorities().stream()
                .noneMatch(a -> SHIFT_READ_ROLES.contains(a.getAuthority()))) {
            return false;
        }
        // Gateway delegation is the supported wire; no service-only identity or raw header
        // fallback.
        for (String name :
                List.of(
                        "X-User-Id",
                        "X-User-Role",
                        "X-Internal-Secret",
                        "X-Tenant-Id",
                        "X-Branch-Id")) {
            if (Collections.list(request.getHeaders(name)).size() != 1) {
                return false;
            }
        }
        try {
            UUID.fromString(authentication.getName());
            return authentication.getName().equals(request.getHeader("X-User-Id").trim())
                    && UUID.fromString(request.getHeader("X-Tenant-Id").trim())
                            .equals(TenantContextHolder.getTenantId())
                    && UUID.fromString(request.getHeader("X-Branch-Id").trim())
                            .equals(TenantContextHolder.getBranchId());
        } catch (IllegalArgumentException invalidIdentityOrScope) {
            return false;
        }
    }
}
