package com.bf.gateway.security;

import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import reactor.core.Disposable;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Duration;
import java.util.Set;

/** Keep TLS setup out of the first protected request on the local multi-service stack. */
@Component
@Profile("local & !prod & !production")
final class LocalAuthConnections implements SmartLifecycle {
    private final AccessVerificationClient verification;
    private final String authority;
    private final String jwks;
    private volatile Disposable task;

    LocalAuthConnections(
            AccessVerificationClient verification,
            @Value("${access.verify.uri:}") String authority,
            @Value("${gateway.auth.jwk-set-uri:}") String jwks) {
        this.verification = verification;
        this.authority = authority;
        this.jwks = jwks;
    }

    static boolean allowed(URI keys, URI endpoint) {
        return "https".equals(keys.getScheme())
                && "https".equals(endpoint.getScheme())
                && keys.getHost() != null
                && Set.of("localhost", "127.0.0.1", "[::1]").contains(keys.getHost())
                && keys.getHost().equals(endpoint.getHost())
                && keys.getPort() == endpoint.getPort()
                && keys.getRawUserInfo() == null
                && endpoint.getRawUserInfo() == null
                && keys.getRawQuery() == null
                && keys.getRawFragment() == null
                && "/.well-known/jwks.json".equals(keys.getRawPath())
                && "/internal/auth/v1/access-verify".equals(endpoint.getRawPath());
    }

    @Override
    public synchronized void start() {
        if (isRunning()) {
            return;
        }
        URI keys;
        URI endpoint;
        try {
            keys = URI.create(jwks);
            endpoint = URI.create(authority);
        } catch (IllegalArgumentException ignored) {
            return;
        }
        if (!allowed(keys, endpoint)) {
            return;
        }
        // The decoder uses shared Reactor connections. Access verification has its own bounded
        // pool.
        Mono<Void> shared =
                WebClient.create()
                        .get()
                        .uri(keys)
                        .retrieve()
                        .bodyToMono(String.class)
                        .flatMap(
                                body ->
                                        Mono.fromCallable(
                                                () -> {
                                                    // Load the same Nimbus key parsing and RSA
                                                    // provider classes as the first JWT.
                                                    // The decoder still owns key selection,
                                                    // rotation and signature validation.
                                                    for (var key : JWKSet.parse(body).getKeys()) {
                                                        if (key instanceof RSAKey rsa) {
                                                            new RSASSAVerifier(rsa.toRSAPublicKey())
                                                                    .getJCAContext();
                                                        }
                                                    }
                                                    return true;
                                                }))
                        .then();
        Mono<Void> dedicated =
                Mono.defer(() -> verification.warmConnection(keys))
                        .timeout(Duration.ofSeconds(4))
                        .onErrorResume(error -> Mono.empty());
        task =
                Mono.when(
                                shared.timeout(Duration.ofSeconds(4))
                                        .onErrorResume(error -> Mono.empty()),
                                dedicated.repeatWhen(
                                        done -> done.delayElements(Duration.ofSeconds(12))))
                        .subscribe();
    }

    @Override
    public synchronized void stop() {
        if (task != null) {
            task.dispose();
        }
        task = null;
    }

    @Override
    public boolean isRunning() {
        return task != null && !task.isDisposed();
    }
}
