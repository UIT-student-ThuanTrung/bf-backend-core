package com.bf.inventory.security;

import com.bf.common.dto.ApiResponse;
import com.bf.common.security.InternalAuthFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Configuration
public class InventorySecurity {

    /**
     * Inventory has its own typed identity filter. Do not run the common servlet filter afterwards
     * and replace InventoryIdentity with a String.
     */
    @Bean
    FilterRegistrationBean<InternalAuthFilter> inventoryCommonIdentityRegistration(
            InternalAuthFilter filter) {
        var registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    SecurityFilterChain inventoryChain(
            HttpSecurity http,
            @Value("${inventory.internal-secret}") String gatewaySecret,
            @Value("${inventory.recipe-secret}") String recipeSecret,
            @Value("${ORDER_INVENTORY_SECRET:}") String orderSecret,
            @Value("${inventory.cashflow-secret:}") String cashflowSecret)
            throws Exception {
        if (gatewaySecret.isBlank()
                || recipeSecret.isBlank()
                || gatewaySecret.equals(recipeSecret)) {
            throw new IllegalStateException(
                    "Distinct nonempty gateway and Recipe secrets are required");
        }
        if (!orderSecret.isBlank()
                && (orderSecret.equals(gatewaySecret) || orderSecret.equals(recipeSecret))) {
            throw new IllegalStateException(
                    "Order credential must be distinct from gateway and Recipe read credentials");
        }
        if (!cashflowSecret.isBlank()
                && (cashflowSecret.equals(gatewaySecret)
                        || cashflowSecret.equals(recipeSecret)
                        || cashflowSecret.equals(orderSecret))) {
            throw new IllegalStateException(
                    "Receipt drawer transport must use a distinct credential");
        }
        http.csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        a ->
                                a.requestMatchers("/v3/api-docs", "/v3/api-docs/**", "/error")
                                        .permitAll()
                                        .anyRequest()
                                        .authenticated())
                .exceptionHandling(
                        e ->
                                e.authenticationEntryPoint((q, r, x) -> error(r, 401))
                                        .accessDeniedHandler((q, r, x) -> error(r, 403)))
                .addFilterBefore(
                        new IdentityFilter(
                                gatewaySecret, recipeSecret, orderSecret, cashflowSecret),
                        UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    private static void error(HttpServletResponse response, int code) throws IOException {
        response.setStatus(code);
        response.setContentType("application/json");
        JsonMapper.builder()
                .findAndAddModules()
                .build()
                .writeValue(response.getOutputStream(), ApiResponse.error(code, "Access denied"));
    }

    static class IdentityFilter extends OncePerRequestFilter {
        private final String gatewaySecret;
        private final String recipeSecret;
        private final String orderSecret;
        private final String cashflowSecret;

        IdentityFilter(String gatewaySecret, String recipeSecret, String orderSecret) {
            this(gatewaySecret, recipeSecret, orderSecret, "");
        }

        IdentityFilter(
                String gatewaySecret,
                String recipeSecret,
                String orderSecret,
                String cashflowSecret) {
            this.cashflowSecret = cashflowSecret;
            this.gatewaySecret = gatewaySecret;
            this.recipeSecret = recipeSecret;
            this.orderSecret = orderSecret;
        }

        IdentityFilter(String gatewaySecret, String recipeSecret) {
            this(gatewaySecret, recipeSecret, "");
        }

        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
            return request.getMethod().equals("GET")
                    && (request.getRequestURI().equals("/v3/api-docs")
                            || request.getRequestURI().startsWith("/v3/api-docs/"));
        }

        private boolean matches(String supplied, String expected) {
            return supplied != null
                    && MessageDigest.isEqual(
                            supplied.getBytes(StandardCharsets.UTF_8),
                            expected.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        protected void doFilterInternal(
                HttpServletRequest q, HttpServletResponse r, FilterChain chain)
                throws ServletException, IOException {
            SecurityContextHolder.clearContext();
            try {
                String secret = q.getHeader("X-Internal-Secret");
                if (q.getRequestURI().equals("/internal/inventory/receipt-drawers")) {
                    if (!"POST".equals(q.getMethod())
                            || cashflowSecret.isBlank()
                            || !matches(secret, cashflowSecret)
                            || Collections.list(q.getHeaders("X-Internal-Secret")).size() != 1) {
                        error(r, 401);
                        return;
                    }
                    var gate =
                            new UsernamePasswordAuthenticationToken(
                                    "receipt-drawers",
                                    null,
                                    List.of(new SimpleGrantedAuthority("ROLE_CASHFLOW_DRAWERS")));
                    SecurityContextHolder.getContext().setAuthentication(gate);
                    chain.doFilter(q, r);
                    return;
                }
                boolean recipe = matches(secret, recipeSecret);
                boolean internal =
                        q.getRequestURI().equals("/internal/inventory/consumptions")
                                || q.getRequestURI().equals("/internal/inventory/consumptions/waste")
                                || q.getRequestURI().equals("/internal/inventory/consumptions/refund-waste")
                                || q.getRequestURI().equals("/internal/inventory/consumptions/sequenced")
                                || q.getRequestURI()
                                        .equals("/internal/inventory/consumptions/reverse");
                boolean order = internal && !orderSecret.isBlank() && matches(secret, orderSecret);
                if (internal && !order) {
                    error(r, 401);
                    return;
                }
                if (!order && !recipe && !matches(secret, gatewaySecret)) {
                    error(r, 401);
                    return;
                }
                InventoryIdentity identity;
                try {
                    UUID tenant = UUID.fromString(q.getHeader("X-Tenant-Id"));
                    String branch = q.getHeader("X-Branch-Id");
                    UUID branchId = branch == null ? null : UUID.fromString(branch);
                    UUID userId = recipe ? null : UUID.fromString(q.getHeader("X-User-Id"));
                    String role =
                            order ? "ORDER" : (recipe ? "RECIPE" : q.getHeader("X-User-Role"));
                    identity = new InventoryIdentity(tenant, branchId, userId, role);
                    if (order && identity.branchId() == null) {
                        error(r, 401);
                        return;
                    }
                } catch (IllegalArgumentException | NullPointerException ex) {
                    error(r, 401);
                    return;
                }
                if (identity.role() == null) {
                    error(r, 403);
                    return;
                }
                var authorities = List.of(new SimpleGrantedAuthority("ROLE_" + identity.role()));
                var auth = new UsernamePasswordAuthenticationToken(identity, null, authorities);
                SecurityContextHolder.getContext().setAuthentication(auth);
                chain.doFilter(q, r);
            } finally {
                SecurityContextHolder.clearContext();
            }
        }
    }
}
