package com.bf.recipe.versioned;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

public class ProductionAccessFilter extends OncePerRequestFilter {
    private final String inventorySecret;
    private final String orderSecret;

    public ProductionAccessFilter(String inventorySecret) {
        this(inventorySecret, null);
    }

    public ProductionAccessFilter(String inventorySecret, String orderSecret) {
        this.inventorySecret = inventorySecret != null ? inventorySecret : "";
        this.orderSecret = orderSecret != null ? orderSecret : "";
    }

    @Override
    protected void doFilterInternal(HttpServletRequest q, HttpServletResponse r, FilterChain chain) throws ServletException, IOException {
        if (!q.getRequestURI().startsWith("/internal/recipes/")) {
            chain.doFilter(q, r);
            return;
        }
        String supplied = q.getHeader("X-Internal-Secret");
        if (supplied == null) {
            r.sendError(401);
            return;
        }

        boolean matchInventory = !inventorySecret.isBlank() && MessageDigest.isEqual(
                inventorySecret.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));
        boolean matchOrder = !orderSecret.isBlank() && MessageDigest.isEqual(
                orderSecret.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));

        if (!matchInventory && !matchOrder) {
            r.sendError(401);
            return;
        }

        try {
            java.util.UUID.fromString(q.getHeader("X-Tenant-Id"));
        } catch (Exception e) {
            r.sendError(400);
            return;
        }

        String role = matchOrder ? "ROLE_SERVICE_ORDER" : "ROLE_SERVICE_INVENTORY";
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                matchOrder ? "order" : "inventory", null, List.of(new SimpleGrantedAuthority(role))));
        try {
            chain.doFilter(q, r);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
