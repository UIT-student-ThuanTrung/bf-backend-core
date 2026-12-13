package com.bf.auth.config;

import com.bf.common.security.ExternalJwtKeys;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;

import jakarta.annotation.PostConstruct;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

@Slf4j
@Component
@RequiredArgsConstructor
public class RsaKeyProvider {

    private final JwtProperties jwtProperties;

    @Getter private RSAPrivateKey privateKey;

    @Getter private RSAPublicKey publicKey;

    @Getter private RSAKey rsaKey;

    @Getter private JWKSet jwkSet;

    @PostConstruct
    public void init() {
        try {
            log.info(
                    "Initializing RSA Key Pair for JWT RS256 signing (Key ID: {})",
                    jwtProperties.getKeyId());
            var signing = loadPrivateKey();
            String pem = jwtProperties.getPublicKeyPem();
            var verification =
                    ExternalJwtKeys.publicKey(
                            StringUtils.hasText(pem)
                                    ? pem
                                    : ExternalJwtKeys.read(jwtProperties.getPublicKeyPath()));
            var proof = Signature.getInstance("SHA256withRSA");
            byte[] challenge = "JWT startup key check".getBytes(StandardCharsets.US_ASCII);
            proof.initSign(signing);
            proof.update(challenge);
            byte[] signed = proof.sign();
            proof.initVerify(verification);
            proof.update(challenge);
            if (!proof.verify(signed)) {
                throw new IllegalStateException("Mismatched JWT keys");
            }
            this.privateKey = signing;
            this.publicKey = verification;

            this.rsaKey =
                    new RSAKey.Builder(this.publicKey)
                            .privateKey(this.privateKey)
                            .keyID(jwtProperties.getKeyId())
                            .keyUse(KeyUse.SIGNATURE)
                            .algorithm(JWSAlgorithm.RS256)
                            .build();

            this.jwkSet = new JWKSet(this.rsaKey.toPublicJWK());
            log.info("RSA Key Pair and JWK Set initialized successfully");
        } catch (Exception e) {
            // Do not expose injected PEM, file locations or decoder exception messages.
            throw new IllegalStateException(
                    "JWT requires a valid, non-retired external RSA key pair");
        }
    }

    private RSAPrivateKey loadPrivateKey() throws Exception {
        String pem = jwtProperties.getPrivateKeyPem();
        String keyContent =
                StringUtils.hasText(pem)
                        ? pem
                        : ExternalJwtKeys.read(jwtProperties.getPrivateKeyPath());

        String cleanedKey =
                keyContent
                        .replace("-----BEGIN PRIVATE KEY-----", "")
                        .replace("-----END PRIVATE KEY-----", "")
                        .replaceAll("\\s+", "");

        byte[] keyBytes = Base64.getDecoder().decode(cleanedKey);
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(keyBytes);
        KeyFactory keyFactory = KeyFactory.getInstance("RSA");
        return (RSAPrivateKey) keyFactory.generatePrivate(spec);
    }
}
