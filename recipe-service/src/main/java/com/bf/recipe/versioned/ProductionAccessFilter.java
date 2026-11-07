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

/** Dedicated read-only Inventory credential. Never grants access to public write APIs. */
public class ProductionAccessFilter extends OncePerRequestFilter {
    private final String secret;
    public ProductionAccessFilter(String secret) { this.secret=secret; }
    @Override protected void doFilterInternal(HttpServletRequest q,HttpServletResponse r,FilterChain chain) throws ServletException,IOException {
        if(!q.getRequestURI().startsWith("/internal/recipes/")) { chain.doFilter(q,r);return; }
        String supplied=q.getHeader("X-Internal-Secret");
        if(!q.getMethod().equals("GET") || secret.isBlank() || supplied==null || !MessageDigest.isEqual(
                secret.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8))) { r.sendError(401);return; }
        try { java.util.UUID.fromString(q.getHeader("X-Tenant-Id")); }
        catch(Exception e) { r.sendError(400);return; }
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("inventory",null,
                List.of(new SimpleGrantedAuthority("ROLE_SERVICE_INVENTORY"))));
        try { chain.doFilter(q,r); } finally { SecurityContextHolder.clearContext(); }
    }
}
