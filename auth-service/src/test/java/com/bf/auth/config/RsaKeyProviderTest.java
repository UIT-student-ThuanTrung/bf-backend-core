package com.bf.auth.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

class RsaKeyProviderTest {
    private final JwtProperties properties = new JwtProperties();
    private final RsaKeyProvider provider = new RsaKeyProvider(properties);
    private final String signing =
            Base64.getEncoder().encodeToString(TestJwtKeys.PAIR.getPrivate().getEncoded());
    private final String verification =
            Base64.getEncoder().encodeToString(TestJwtKeys.PAIR.getPublic().getEncoded());

    @Test
    void externalFilesAndPublicOnlyJwks(@TempDir Path temp) throws Exception {
        properties.setPrivateKeyPath(
                Files.writeString(temp.resolve("signing.pem"), signing).toUri().toString());
        properties.setPublicKeyPath(
                Files.writeString(temp.resolve("verify.pem"), verification).toString());
        provider.init();
        assertThat(provider.getPrivateKey()).isEqualTo(TestJwtKeys.PAIR.getPrivate());
        assertThat(provider.getJwkSet().getKeys()).hasSize(1);
        assertThat(provider.getJwkSet().getKeys().getFirst().isPrivate()).isFalse();
        assertThat(provider.getJwkSet().getKeys().getFirst().getKeyID())
                .isEqualTo(properties.getKeyId());
    }

    @Test
    void injectedKeysTakePriority() {
        properties.setPrivateKeyPem(signing);
        properties.setPublicKeyPem(verification);
        properties.setPrivateKeyPath("classpath:invalid");
        provider.init();
        assertThat(provider.getPublicKey()).isEqualTo(TestJwtKeys.PAIR.getPublic());
    }

    @Test
    void missingPartialAndClasspathFailClosed() {
        reject();
        properties.setPublicKeyPem(verification);
        reject();
        properties.setPrivateKeyPath("classpath:certs/private_key.pem");
        reject();
        properties.setPrivateKeyPath("relative.pem");
        reject();
    }

    @Test
    void mismatchAndBadEncodingNeverExposeInput() {
        properties.setPrivateKeyPem(signing);
        properties.setPublicKeyPem(
                Base64.getEncoder()
                        .encodeToString(TestJwtKeys.generate().getPublic().getEncoded()));
        reject();
        properties.setPrivateKeyPem("invalid!" + signing);
        reject();
    }

    private void reject() {
        assertThatThrownBy(provider::init)
                .isInstanceOf(IllegalStateException.class)
                .hasNoCause()
                .hasMessageNotContaining(signing);
        assertThat(provider.getJwkSet()).isNull();
    }
}
