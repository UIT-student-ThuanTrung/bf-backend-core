package com.bf.auth.config;

import jakarta.validation.constraints.NotBlank;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "jwt")
@Validated
public class JwtProperties {

    /**
     * JWT Issuer (iss) claim.
     */
    private String issuer = "bf-auth-service";

    /**
     * Key ID (kid) for JWK Set.
     */
    private String keyId = "bf-auth-key-v1";

    /** Audience granted only by staff access-token issuance, not platform/support tokens. */
    @NotBlank
    private String tableWebsocketAudience = "bf-table-ws";

    /**
     * Default token expiration duration in seconds (default: 8 hours = 28800s).
     */
    private long expirationSeconds = 28800L;

    /**
     * Path to RSA private key PEM file (e.g. classpath:certs/private_key.pem).
     */
    private String privateKeyPath = "classpath:certs/private_key.pem";

    /**
     * Path to RSA public key PEM file (e.g. classpath:certs/public_key.pem).
     */
    private String publicKeyPath = "classpath:certs/public_key.pem";

    /**
     * Optional raw private key PEM content (for secret injection via environment variables).
     */
    private String privateKeyPem;

    /**
     * Optional raw public key PEM content (for secret injection via environment variables).
     */
    private String publicKeyPem;
}

