package com.bf.table.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.net.URI;
import java.time.Duration;

@Configuration(proxyBeanMethods = false)
public class WebSocketJwtConfig {
    @Bean
    public JwtDecoder tableWebSocketJwtDecoder(
            @Value("${table.websocket.jwt.issuer:}") String issuer,
            @Value("${table.websocket.jwt.jwk-set-uri:}") String jwksUri,
            @Value("${table.websocket.jwt.audience:}") String audience) {
        if (issuer.isBlank() || audience.isBlank() || jwksUri.isBlank()) {
            throw new IllegalArgumentException("Table WebSocket JWT trust configuration is required");
        }
        URI uri = URI.create(jwksUri);
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                || uri.getQuery() != null) {
            throw new IllegalArgumentException("Invalid trusted WebSocket JWKS URI");
        }
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwksUri)
                .jwsAlgorithm(SignatureAlgorithm.RS256).build();
        JwtTimestampValidator timestamp = new JwtTimestampValidator(Duration.ZERO);
        timestamp.setAllowEmptyExpiryClaim(false);
        OAuth2TokenValidator<Jwt> claims = jwt -> {
            try {
                Object kid = jwt.getHeaders().get("kid");
                if (!"RS256".equals(jwt.getHeaders().get("alg")) || !(kid instanceof String key) || key.isBlank()
                        || jwt.getHeaders().containsKey("jku") || jwt.getHeaders().containsKey("x5u")
                        || jwt.getAudience() == null || !jwt.getAudience().contains(audience)
                        || elevated(jwt, "is_platform_admin") || elevated(jwt, "is_support_access")) {
                    return invalid();
                }
                WebSocketAuthChannelInterceptor.identityFrom(jwt);
                return OAuth2TokenValidatorResult.success();
            } catch (IllegalArgumentException | ClassCastException failure) {
                return invalid();
            }
        };
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                timestamp, new JwtIssuerValidator(issuer), claims));
        return decoder;
    }

    private static boolean elevated(Jwt jwt, String claim) {
        return jwt.hasClaim(claim) && !Boolean.FALSE.equals(jwt.getClaims().get(claim));
    }

    private static OAuth2TokenValidatorResult invalid() {
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "Invalid WebSocket identity", null));
    }
}
