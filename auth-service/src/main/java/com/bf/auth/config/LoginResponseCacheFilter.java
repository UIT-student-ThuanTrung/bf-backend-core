package com.bf.auth.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.util.List;

@Component
public class LoginResponseCacheFilter extends OncePerRequestFilter {
    private static final List<PathPattern> ROUTES =
            List.of(
                            "/api/v1/auth/staffs/login",
                            "/api/v1/auth/staffs/refresh",
                            "/api/v1/auth/login",
                            "/api/v1/auth/forgot-password",
                            "/api/v1/auth/reset-password",
                            "/api/v1/auth/reset-password/validate",
                            "/api/v1/auth/switch-tenant")
                    .stream()
                    .map(PathPatternParser.defaultInstance::parse)
                    .toList();

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var path = ServletRequestPathUtils.parse(request).pathWithinApplication();
        if (ROUTES.stream().anyMatch(route -> route.matches(path))) {
            response.setHeader("Cache-Control", "no-store");
        }
        chain.doFilter(request, response);
    }
}
