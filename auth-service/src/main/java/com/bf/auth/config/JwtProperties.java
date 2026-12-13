package com.bf.auth.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "jwt")
public class JwtProperties {

    /**
     * JWT Issuer (iss) claim.
     */
    private String issuer = "bf-auth-service";

    /**
     * Key ID (kid) for JWK Set.
     */
    private String keyId = "bf-auth-key-v1";

    /**
     * Default token expiration duration in seconds (default: 8 hours = 28800s).
     */
    private long expirationSeconds = 28800L;

    /**
     * External RSA private key file, absolute path or file URI.
     */
    private String privateKeyPath;

    /**
     * External RSA public key file, absolute path or file URI.
     */
    private String publicKeyPath;

    /**
     * Optional raw private key PEM content (for secret injection via environment variables).
     */
    private String privateKeyPem;

    /**
     * Optional raw public key PEM content (for secret injection via environment variables).
     */
    private String publicKeyPem;
}

