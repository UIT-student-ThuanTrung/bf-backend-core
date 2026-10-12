package com.bf.auth.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import static org.assertj.core.api.Assertions.assertThat;

class RsaKeyProviderTest {

    @Test
    @DisplayName("RSA: Should load valid RSA key pair and JWK Set from classpath PEM files")
    void init_ShouldLoadKeysFromClasspathSuccessfully() {
        JwtProperties properties = new JwtProperties();
        properties.setKeyId("bf-auth-key-v1");
        properties.setPrivateKeyPath("classpath:certs/private_key.pem");
        properties.setPublicKeyPath("classpath:certs/public_key.pem");

        RsaKeyProvider keyProvider = new RsaKeyProvider(properties, new DefaultResourceLoader());
        keyProvider.init();

        assertThat(keyProvider.getPrivateKey()).isNotNull();
        assertThat(keyProvider.getPublicKey()).isNotNull();
        assertThat(keyProvider.getRsaKey()).isNotNull();
        assertThat(keyProvider.getJwkSet()).isNotNull();

        assertThat(keyProvider.getRsaKey().getKeyID()).isEqualTo("bf-auth-key-v1");
        assertThat(keyProvider.getJwkSet().getKeys()).hasSize(1);
    }
}

