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

    /** JWT Issuer (iss) claim. */
    private String issuer = "bf-auth-service";

    /** Key ID (kid) for JWK Set. */
    private String keyId = "bf-auth-key-v1";

    /** Audience granted only by staff access-token issuance, not platform/support tokens. */
    @NotBlank private String tableWebsocketAudience = "bf-table-ws";

    /** Default token expiration duration in seconds (default: 8 hours = 28800s). */
    private long expirationSeconds = 28800L;

    /** Explicit external PKCS#8 and X.509 files. PEM injection takes precedence per key. */
    private String privateKeyPath;

    private String publicKeyPath;

    /** Optional raw private key PEM content (for secret injection via environment variables). */
    private String privateKeyPem;

    /** Optional raw public key PEM content (for secret injection via environment variables). */
    private String publicKeyPem;
}
