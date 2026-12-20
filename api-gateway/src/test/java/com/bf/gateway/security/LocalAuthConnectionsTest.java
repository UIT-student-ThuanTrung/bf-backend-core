package com.bf.gateway.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import java.net.URI;

class LocalAuthConnectionsTest {
    private static final URI AUTH =
            URI.create("https://localhost:28083/internal/auth/v1/access-verify");
    private static final URI KEYS = URI.create("https://localhost:28083/.well-known/jwks.json");

    @Test
    void onlyPublicKeyReadOnLocalAuthOrigin() {
        assertThat(LocalAuthConnections.allowed(KEYS, AUTH)).isTrue();
        for (String url :
                new String[] {
                    "http://localhost:28083/.well-known/jwks.json",
                    "https://localhost:28084/.well-known/jwks.json",
                    "https://other.example:28083/.well-known/jwks.json",
                    "https://user@localhost:28083/.well-known/jwks.json",
                    KEYS + "?q=test",
                    AUTH.toString()
                }) {
            assertThat(LocalAuthConnections.allowed(URI.create(url), AUTH)).isFalse();
        }
    }

    @Test
    void missingConfigurationDoesNotStartNetworkWork() {
        var warmup = new LocalAuthConnections(null, "", "");
        warmup.start();
        assertThat(warmup.isRunning()).isFalse();
        warmup.stop();
        var malformed = new LocalAuthConnections(null, "not a URI", KEYS.toString());
        malformed.start();
        assertThat(malformed.isRunning()).isFalse();
    }
}
