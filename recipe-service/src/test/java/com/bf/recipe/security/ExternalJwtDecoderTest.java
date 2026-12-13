package com.bf.recipe.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.bf.common.multitenancy.TenantContextFilter;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

class ExternalJwtDecoderTest {
    private final SecurityConfig config =
            new SecurityConfig(
                    mock(JwtRoleConverter.class),
                    mock(AccessVerificationClient.class),
                    mock(TenantContextFilter.class));

    @Test
    void noImplicitTrustOrClasspathFallback() {
        assertThatThrownBy(config::jwtDecoder).isInstanceOf(IllegalStateException.class);
        ReflectionTestUtils.setField(config, "publicKeyLocation", "classpath:certs/public_key.pem");
        assertThatThrownBy(config::jwtDecoder).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void explicitJwksTakesPrecedenceWithoutFetchingAtStartup() {
        ReflectionTestUtils.setField(config, "jwkSetUri", "http://127.0.0.1:1/test-only/jwks");
        assertThat(config.jwtDecoder()).isNotNull();
    }

    @Test
    void onlySignaturesFromConfiguredFileAreAccepted(@TempDir Path directory) throws Exception {
        var key = new RSAKeyGenerator(2048).generate();
        var file = Files.writeString(
                directory.resolve("public.pem"),
                Base64.getEncoder().encodeToString(key.toRSAPublicKey().getEncoded()));
        ReflectionTestUtils.setField(config, "publicKeyLocation", file.toUri().toString());
        var decoder = config.jwtDecoder();
        var claims = new JWTClaimsSet.Builder().subject("fixture").build();
        var token = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        token.sign(new RSASSASigner(key));
        assertThat(decoder.decode(token.serialize()).getSubject()).isEqualTo("fixture");
        var other = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        other.sign(new RSASSASigner(new RSAKeyGenerator(2048).generate()));
        assertThatThrownBy(() -> decoder.decode(other.serialize())).isInstanceOf(JwtException.class);
    }
}
