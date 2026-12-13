package com.bf.recipe.security;

import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextFilter;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.ExternalJwtKeys;
import com.bf.recipe.versioned.ProductionAccessFilter;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.server.PathContainer;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity(prePostEnabled = true)
@RequiredArgsConstructor
@Slf4j
public class SecurityConfig {
    private static final PathPattern RECIPES =
            PathPatternParser.defaultInstance.parse("/api/v1/recipes/**");

    private final JwtRoleConverter jwtRoleConverter;
    private final AccessVerificationClient accessVerification;
    private final TenantContextFilter tenantContextFilter;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Bean
    public ObjectMapper objectMapper() {
        return this.objectMapper;
    }

    @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri:}")
    private String jwkSetUri;

    @Value("${spring.security.oauth2.resourceserver.jwt.public-key-location:}")
    private String publicKeyLocation;

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            @Value("${INVENTORY_RECIPE_SECRET:}") String inventoryRecipeSecret,
            @Value("${recipe.order-secret:${security.internal.secret-key:recipe-internal-secret}}")
                    String orderSecret)
            throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        auth ->
                                auth.requestMatchers(
                                                "/v3/api-docs/**",
                                                "/swagger-ui/**",
                                                "/swagger-ui.html",
                                                "/actuator/**",
                                                "/error")
                                        .permitAll()
                                        .anyRequest()
                                        .authenticated())
                .oauth2ResourceServer(
                        oauth2 ->
                                oauth2.jwt(
                                                jwt ->
                                                        jwt.jwtAuthenticationConverter(
                                                                jwtAuthenticationConverter()))
                                        .authenticationEntryPoint(authenticationEntryPoint())
                                        .accessDeniedHandler(accessDeniedHandler()))
                .addFilterBefore(
                        new ProductionAccessFilter(inventoryRecipeSecret, orderSecret),
                        BearerTokenAuthenticationFilter.class)
                .addFilterBefore(
                        new OncePerRequestFilter() {
                            @Override
                            protected void doFilterInternal(
                                    HttpServletRequest q, HttpServletResponse r, FilterChain chain)
                                    throws IOException, ServletException {
                                q.setAttribute("access.admission.started", System.nanoTime());
                                try {
                                    chain.doFilter(q, r);
                                } catch (AuthenticationServiceException unavailable) {
                                    if (r.isCommitted()) {
                                        throw unavailable;
                                    }
                                    SecurityContextHolder.clearContext();
                                    TenantContextHolder.clear();
                                    r.setStatus(503);
                                    r.setContentType("application/json");
                                    r.setHeader("Cache-Control", "no-store");
                                    objectMapper.writeValue(
                                            r.getOutputStream(),
                                            ApiResponse.error(
                                                    503, "Access verification unavailable"));
                                }
                            }
                        },
                        BearerTokenAuthenticationFilter.class)
                .addFilterAfter(tenantContextFilter, BearerTokenAuthenticationFilter.class)
                .addFilterAfter(
                        new OncePerRequestFilter() {
                            @Override
                            protected void doFilterInternal(
                                    HttpServletRequest q, HttpServletResponse r, FilterChain chain)
                                    throws IOException, ServletException {
                                PathContainer path =
                                        ServletRequestPathUtils.parse(q).pathWithinApplication();
                                if (RECIPES.matches(path)) {
                                    try {
                                        var authentication =
                                                SecurityContextHolder.getContext()
                                                        .getAuthentication();
                                        if (!(authentication
                                                instanceof JwtAuthenticationToken jwt)) {
                                            throw new AccessVerificationClient.Denied(401);
                                        }
                                        if (TenantContextHolder.getTenantId() != null
                                                && !Objects.equals(
                                                        TenantContextHolder.getTenantId()
                                                                .toString(),
                                                        jwt.getToken()
                                                                .getClaimAsString("tenant_id"))) {
                                            throw new AccessVerificationClient.Denied(401);
                                        }
                                        String tenant =
                                                jwt.getToken().getClaimAsString("tenant_id");
                                        String branch =
                                                jwt.getToken().getClaimAsString("branch_id");
                                        if (tenant == null) {
                                            throw new AccessVerificationClient.Denied(403);
                                        }
                                        if (TenantContextHolder.getBranchId() != null
                                                && !Objects.equals(
                                                        TenantContextHolder.getBranchId()
                                                                .toString(),
                                                        branch)) {
                                            throw new AccessVerificationClient.Denied(401);
                                        }
                                        long deadline =
                                                accessVerification.verifyUntil(
                                                        jwt.getToken().getTokenValue(),
                                                        q.getMethod(),
                                                        path.value());
                                        try {
                                            TenantContextHolder.setTenantId(
                                                    UUID.fromString(tenant));
                                            TenantContextHolder.setBranchId(
                                                    branch == null
                                                            ? null
                                                            : UUID.fromString(branch));
                                        } catch (IllegalArgumentException malformed) {
                                            throw new AccessVerificationClient.Denied(401);
                                        }
                                        Object started = q.getAttribute("access.admission.started");
                                        if (!(started instanceof Long start)
                                                || System.nanoTime() >= deadline
                                                || TimeUnit.NANOSECONDS.toMillis(
                                                                System.nanoTime() - start)
                                                        >= 1000) {
                                            throw new AccessVerificationClient.Denied(503);
                                        }
                                    } catch (AccessVerificationClient.Denied denied) {
                                        r.setStatus(denied.status());
                                        r.setContentType("application/json");
                                        r.setHeader("Cache-Control", "no-store");
                                        objectMapper.writeValue(
                                                r.getOutputStream(),
                                                ApiResponse.error(
                                                        denied.status(),
                                                        denied.status() == 401
                                                                        && SecurityContextHolder
                                                                                        .getContext()
                                                                                        .getAuthentication()
                                                                                == null
                                                                ? "Full authentication is required"
                                                                      + " to access this resource"
                                                                : "Access verification rejected"));
                                        return;
                                    }
                                }
                                chain.doFilter(q, r);
                            }
                        },
                        TenantContextFilter.class);

        return http.build();
    }

    @Bean
    public JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwtRoleConverter);
        return converter;
    }

    @Bean
    public JwtDecoder jwtDecoder() {
        if (StringUtils.hasText(jwkSetUri)) {
            log.info("Configuring JwtDecoder using JWKS URI: {}", jwkSetUri);
            var factory =
                    new JdkClientHttpRequestFactory(
                            HttpClient.newBuilder().connectTimeout(Duration.ofMillis(100)).build());
            factory.setReadTimeout(Duration.ofMillis(250));
            return NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                    .restOperations(new RestTemplate(factory))
                    .build();
        }

        try {
            var key = ExternalJwtKeys.publicKey(ExternalJwtKeys.read(publicKeyLocation));
            return NimbusJwtDecoder.withPublicKey(key).build();
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Recipe requires Auth JWKS or a valid external RSA public key");
        }
    }

    @Bean
    public AuthenticationEntryPoint authenticationEntryPoint() {
        return (request, response, authException) -> {
            log.warn(
                    "Unauthorized access to {}: {}",
                    request.getRequestURI(),
                    authException.getMessage());
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            ApiResponse<Void> apiResponse =
                    ApiResponse.error(
                            HttpServletResponse.SC_UNAUTHORIZED,
                            "Full authentication is required to access this resource");
            objectMapper.writeValue(response.getOutputStream(), apiResponse);
        };
    }

    @Bean
    public AccessDeniedHandler accessDeniedHandler() {
        return (request, response, accessDeniedException) -> {
            log.warn(
                    "Forbidden access to {}: {}",
                    request.getRequestURI(),
                    accessDeniedException.getMessage());
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            ApiResponse<Void> apiResponse =
                    ApiResponse.error(
                            HttpServletResponse.SC_FORBIDDEN,
                            "Access denied: You do not have permission to perform this action");
            objectMapper.writeValue(response.getOutputStream(), apiResponse);
        };
    }

    @Bean
    public FilterRegistrationBean<TenantContextFilter> tenantFilterRegistration(
            TenantContextFilter filter) {
        FilterRegistrationBean<TenantContextFilter> registration =
                new FilterRegistrationBean<>(filter);
        registration.setEnabled(
                false); // Ngăn chặn tự động đăng ký servlet filter để chỉ chạy trong
                        // SecurityFilterChain
        return registration;
    }
}
