package com.bf.auth.config;

import org.springframework.core.env.MapPropertySource;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * In-memory keys for the Spring test JVM only. Packaged providers get independent fixture files.
 */
public final class TestJwtKeys implements ContextCustomizerFactory {
    static final KeyPair PAIR = generate();

    static KeyPair generate() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final ContextCustomizer KEYS =
            (context, config) ->
                    context.getEnvironment()
                            .getPropertySources()
                            .addFirst(
                                    new MapPropertySource(
                                            "testJwtKeys",
                                            Map.of(
                                                    "jwt.private-key-pem",
                                                            Base64.getEncoder()
                                                                    .encodeToString(
                                                                            PAIR.getPrivate()
                                                                                    .getEncoded()),
                                                    "jwt.public-key-pem",
                                                            Base64.getEncoder()
                                                                    .encodeToString(
                                                                            PAIR.getPublic()
                                                                                    .getEncoded()))));

    @Override
    public ContextCustomizer createContextCustomizer(
            Class<?> testClass, List<ContextConfigurationAttributes> attributes) {
        return KEYS;
    }
}
