package com.bf.auth.config;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import jakarta.annotation.PostConstruct;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;
import org.springframework.util.StringUtils;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

@Slf4j
@Component
@RequiredArgsConstructor
public class RsaKeyProvider {

    private final JwtProperties jwtProperties;
    private final ResourceLoader resourceLoader;

    @Getter
    private RSAPrivateKey privateKey;

    @Getter
    private RSAPublicKey publicKey;

    @Getter
    private RSAKey rsaKey;

    @Getter
    private JWKSet jwkSet;

    @PostConstruct
    public void init() {
        try {
            log.info("Initializing RSA Key Pair for JWT RS256 signing (Key ID: {})", jwtProperties.getKeyId());
            this.privateKey = loadPrivateKey();
            this.publicKey = loadPublicKey();

            this.rsaKey = new RSAKey.Builder(this.publicKey)
                    .privateKey(this.privateKey)
                    .keyID(jwtProperties.getKeyId())
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.RS256)
                    .build();

            this.jwkSet = new JWKSet(this.rsaKey.toPublicJWK());
            log.info("RSA Key Pair and JWK Set initialized successfully");
        } catch (Exception e) {
            log.error("Failed to initialize RSA key pair: {}", e.getMessage(), e);
            throw new IllegalStateException("Could not initialize RSA Key Pair for JWT signing", e);
        }
    }

    private RSAPrivateKey loadPrivateKey() throws Exception {
        String keyContent;
        if (StringUtils.hasText(jwtProperties.getPrivateKeyPem())) {
            keyContent = jwtProperties.getPrivateKeyPem();
        } else {
            Resource resource = resourceLoader.getResource(jwtProperties.getPrivateKeyPath());
            try (InputStream is = resource.getInputStream()) {
                keyContent = StreamUtils.copyToString(is, StandardCharsets.UTF_8);
            }
        }

        String cleanedKey = keyContent
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s+", "");

        byte[] keyBytes = Base64.getDecoder().decode(cleanedKey);
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(keyBytes);
        KeyFactory keyFactory = KeyFactory.getInstance("RSA");
        return (RSAPrivateKey) keyFactory.generatePrivate(spec);
    }

    private RSAPublicKey loadPublicKey() throws Exception {
        String keyContent;
        if (StringUtils.hasText(jwtProperties.getPublicKeyPem())) {
            keyContent = jwtProperties.getPublicKeyPem();
        } else {
            Resource resource = resourceLoader.getResource(jwtProperties.getPublicKeyPath());
            try (InputStream is = resource.getInputStream()) {
                keyContent = StreamUtils.copyToString(is, StandardCharsets.UTF_8);
            }
        }

        String cleanedKey = keyContent
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s+", "");

        byte[] keyBytes = Base64.getDecoder().decode(cleanedKey);
        X509EncodedKeySpec spec = new X509EncodedKeySpec(keyBytes);
        KeyFactory keyFactory = KeyFactory.getInstance("RSA");
        return (RSAPublicKey) keyFactory.generatePublic(spec);
    }
}

