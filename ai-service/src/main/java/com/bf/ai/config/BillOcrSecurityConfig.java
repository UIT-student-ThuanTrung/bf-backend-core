package com.bf.ai.config;

import com.bf.common.dto.ApiResponse;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public class BillOcrSecurityConfig {

    private static final String GATEWAY_SECRET_HEADER = "X-Internal-Secret";

    @Bean
    SecurityFilterChain billOcrSecurity(
            HttpSecurity http,
            Environment environment,
            JsonMapper jsonMapper,
            @Value("${ai.ocr.gateway-secret}") String gatewaySecret
    ) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    auth.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                    auth.requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll();
                    if (environment.acceptsProfiles(Profiles.of("local"))) {
                        auth.requestMatchers("/api/v1/ai/poc/**").permitAll();
                    }
                    auth.requestMatchers("/api/v1/ai/sales/questions")
                            .access((authentication, context) -> new AuthorizationDecision(
                                    authentication.get() instanceof JwtAuthenticationToken jwt
                                    && "OWNER".equals(jwt.getToken().getClaimAsString("role"))
                                    && matchesSecret(gatewaySecret, context.getRequest().getHeader(GATEWAY_SECRET_HEADER))));
                    auth.requestMatchers(HttpMethod.POST, "/api/v1/ai/bill-ocr", "/api/v1/ai/bill-ocr/review")
                            .access((authentication, context) -> {
                                String secret = context.getRequest().getHeader(GATEWAY_SECRET_HEADER);
                                boolean allowed = authentication.get() instanceof JwtAuthenticationToken jwt
                                        && isAllowedRole(jwt.getToken().getClaims().get("role"))
                                        && matchesSecret(gatewaySecret, secret);
                                return new AuthorizationDecision(allowed);
                            });
                    auth.anyRequest().denyAll();
                })
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) ->
                                writeError(response, jsonMapper, HttpStatus.UNAUTHORIZED, "Authentication required"))
                        .accessDeniedHandler((request, response, exception) ->
                                writeError(response, jsonMapper, HttpStatus.FORBIDDEN, "Access denied")))
                .oauth2ResourceServer(resource -> resource
                        .authenticationEntryPoint((request, response, exception) ->
                                writeError(response, jsonMapper, HttpStatus.UNAUTHORIZED, "Authentication required"))
                        .jwt(Customizer.withDefaults()));
        return http.build();
    }

    private static boolean isAllowedRole(Object role) {
        return "OWNER".equals(role) || "MANAGER".equals(role) || "STOREKEEPER".equals(role);
    }

    private static boolean matchesSecret(String expected, String supplied) {
        return !expected.isBlank() && supplied != null && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), supplied.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeError(
            HttpServletResponse response,
            JsonMapper jsonMapper,
            HttpStatus status,
            String message
    ) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        if (status == HttpStatus.UNAUTHORIZED) {
            response.setHeader("WWW-Authenticate", "Bearer");
        }
        jsonMapper.writeValue(response.getOutputStream(), ApiResponse.error(status.value(), message));
    }
}
