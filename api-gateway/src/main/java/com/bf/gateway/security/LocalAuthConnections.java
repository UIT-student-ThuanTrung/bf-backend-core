package com.bf.gateway.security;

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
        URI keys = URI.create(jwks);
        if (!allowed(keys, URI.create(authority))) {
            return;
        }
        // The decoder uses shared Reactor connections. Access verification has its own bounded
        // pool.
        Mono<Void> shared = WebClient.create().get().uri(keys).retrieve().toBodilessEntity().then();
        Mono<Void> dedicated = Mono.defer(() -> verification.warmConnection(keys));
        task =
                Mono.whenDelayError(shared, dedicated)
                        .timeout(Duration.ofSeconds(4))
                        .onErrorResume(error -> Mono.empty())
                        .repeatWhen(done -> done.delayElements(Duration.ofSeconds(12)))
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
