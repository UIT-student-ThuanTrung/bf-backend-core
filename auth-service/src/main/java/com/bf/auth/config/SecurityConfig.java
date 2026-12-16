package com.bf.auth.config;

import com.bf.common.dto.ApiResponse;
import com.bf.common.security.InternalAuthFilter;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.Schema;

import jakarta.servlet.http.HttpServletResponse;

import lombok.RequiredArgsConstructor;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.util.List;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@EnableConfigurationProperties(JwtProperties.class)
@RequiredArgsConstructor
public class SecurityConfig {

    private final InternalAuthFilter internalAuthFilter;
    private final AccessRevocationFilter accessRevocationFilter;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(
                        session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(
                        auth ->
                                auth.requestMatchers(
                                                HttpMethod.POST,
                                                "/api/v1/auth/owner-mfa/login",
                                                "/api/v1/auth/owner-mfa/verify",
                                                "/api/v1/auth/owner-mfa/recovery",
                                                "/api/v1/auth/owner-mfa/re-enrollment",
                                                "/api/v1/auth/owner-mfa/re-enrollment/confirm")
                                        .permitAll()
                                        .requestMatchers(
                                                "/api/v1/auth/registration/**",
                                                "/api/v1/auth/tenants/resolve",
                                                "/api/v1/auth/staffs/login",
                                                "/api/v1/auth/staffs/refresh",
                                                "/api/v1/auth/refresh",
                                                "/api/v1/auth/login",
                                                "/api/v1/auth/forgot-password",
                                                "/api/v1/auth/reset-password",
                                                "/api/v1/auth/reset-password/validate",
                                                "/api/v1/auth/logout",
                                                "/api/v1/platform/auth/**",
                                                "/api/v1/auth/.well-known/jwks.json",
                                                "/.well-known/jwks.json",
                                                "/v3/api-docs/**",
                                                "/swagger-ui/**",
                                                "/swagger-ui.html",
                                                "/error")
                                        .permitAll()
                                        .anyRequest()
                                        .authenticated())
                .exceptionHandling(
                        ex ->
                                ex.authenticationEntryPoint(
                                                (request, response, authException) -> {
                                                    response.setStatus(
                                                            HttpServletResponse.SC_UNAUTHORIZED);
                                                    response.setContentType(
                                                            MediaType.APPLICATION_JSON_VALUE);
                                                    ApiResponse<Void> apiResponse =
                                                            ApiResponse.error(
                                                                    HttpStatus.UNAUTHORIZED.value(),
                                                                    "Unauthorized: Authentication"
                                                                        + " token is missing,"
                                                                        + " invalid or expired");
                                                    objectMapper.writeValue(
                                                            response.getOutputStream(),
                                                            apiResponse);
                                                })
                                        .accessDeniedHandler(
                                                (request, response, accessDeniedException) -> {
                                                    response.setStatus(
                                                            HttpServletResponse.SC_FORBIDDEN);
                                                    response.setContentType(
                                                            MediaType.APPLICATION_JSON_VALUE);
                                                    ApiResponse<Void> apiResponse =
                                                            ApiResponse.error(
                                                                    HttpStatus.FORBIDDEN.value(),
                                                                    "Access denied: You do not have"
                                                                        + " permission to perform"
                                                                        + " this action");
                                                    objectMapper.writeValue(
                                                            response.getOutputStream(),
                                                            apiResponse);
                                                }))
                .addFilterBefore(internalAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(
                        new AccessRevocationFilter.AdmissionStart(), InternalAuthFilter.class)
                .addFilterAfter(accessRevocationFilter, InternalAuthFilter.class);

        return http.build();
    }

    @Bean
    FilterRegistrationBean<AccessRevocationFilter> accessFilterRegistration() {
        var registration = new FilterRegistrationBean<>(accessRevocationFilter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    FilterRegistrationBean<InternalAuthFilter> internalFilterRegistration() {
        var registration = new FilterRegistrationBean<>(internalAuthFilter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    OpenApiCustomizer accessAdmissionContract() {
        // The same predicate drives the actual filter and its generated HTTP contract.
        return api ->
                api.getPaths()
                        .forEach(
                                (path, item) -> {
                                    item.readOperationsMap()
                                            .forEach(
                                                    (method, operation) -> {
                                                        if (!AccessRevocationFilter
                                                                .requiresVerification(
                                                                        method.name(), path)) {
                                                            return;
                                                        }
                                                        for (String code :
                                                                List.of("401", "403", "503")) {
                                                            String description =
                                                                    code.equals("503")
                                                                            ? "Access authority"
                                                                                  + " unavailable"
                                                                                  + " or admission"
                                                                                  + " deadline"
                                                                                  + " exceeded"
                                                                            : "Access credential,"
                                                                                    + " scope or"
                                                                                    + " status"
                                                                                    + " rejected";
                                                            var schema =
                                                                    new Schema<>()
                                                                            .$ref(
                                                                                    "#/components/schemas/ApiResponse");
                                                            var media =
                                                                    new io.swagger.v3.oas.models
                                                                                    .media
                                                                                    .MediaType()
                                                                            .schema(schema);
                                                            var content =
                                                                    new Content()
                                                                            .addMediaType(
                                                                                    "application/json",
                                                                                    media);
                                                            // Swagger types share names with the
                                                            // HTTP response types used above.
                                                            var response =
                                                                    new io.swagger.v3.oas.models
                                                                                    .responses
                                                                                    .ApiResponse()
                                                                            .description(
                                                                                    description)
                                                                            .content(content);
                                                            operation
                                                                    .getResponses()
                                                                    .addApiResponse(code, response);
                                                        }
                                                    });
                                });
    }
}
