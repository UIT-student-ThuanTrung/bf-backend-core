package com.bf.gateway.security;

import jakarta.annotation.PreDestroy;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@Component
public class AccessVerificationClient {
    public static class Denied extends RuntimeException {
        private final int status;

        public Denied(int status) {
            super("Access verification rejected");
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    public record Decision(String credentialDigest, String contextDigest, long validForMillis) {}

    private final String uri;
    private final String credential;
    private final boolean qa;
    private final ConnectionProvider pool;
    private final WebClient client;

    public AccessVerificationClient(
            @Value("${access.verify.uri:}") String uri,
            @Value("${access.verify.credential:}") String credential,
            @Value("${bf.service-trust.allow-loopback-http:false}") boolean qa) {
        this.uri = uri;
        this.credential = credential;
        this.qa = qa;
        pool =
                ConnectionProvider.builder("access-verification")
                        .maxConnections(16)
                        .pendingAcquireMaxCount(16)
                        .pendingAcquireTimeout(Duration.ofMillis(100))
                        .build();
        client =
                WebClient.builder()
                        .clientConnector(
                                new ReactorClientHttpConnector(
                                        HttpClient.create(pool)
                                                .responseTimeout(Duration.ofMillis(650))))
                        .codecs(c -> c.defaultCodecs().maxInMemorySize(8192))
                        .build();
    }

    // Public keys only. Never send the machine credential or a user token on this request.
    Mono<Void> warmConnection(URI keys) {
        return client.get().uri(keys).retrieve().toBodilessEntity().then();
    }

    public Mono<Long> verifyUntil(String token, String method, String path) {
        return Mono.defer(
                () -> {
                    long start = System.nanoTime();
                    try {
                        URI endpoint = URI.create(uri);
                        boolean local =
                                qa
                                        && System.getenv("BF_QA_RUN_ID") != null
                                        && System.getenv("BF_QA_RUN_ID").matches("[a-f0-9]{32}")
                                        && Set.of("127.0.0.1", "localhost", "::1", "[::1]")
                                                .contains(endpoint.getHost());
                        if ((!"https".equals(endpoint.getScheme()) && !local)
                                || endpoint.getUserInfo() != null
                                || endpoint.getQuery() != null
                                || endpoint.getFragment() != null
                                || !credential.matches("[A-Za-z0-9_-]{43}")) {
                            return Mono.error(new Denied(503));
                        }
                        return client.post()
                                .uri(endpoint)
                                .header("Authorization", "Bearer " + credential)
                                .bodyValue(
                                        Map.of(
                                                "credential",
                                                token,
                                                "method",
                                                method,
                                                "path",
                                                path,
                                                "profile",
                                                "GATEWAY"))
                                .exchangeToMono(
                                        response -> {
                                            if (response.statusCode().value() != 200) {
                                                int code = response.statusCode().value();
                                                return response.releaseBody()
                                                        .then(
                                                                Mono.error(
                                                                        new Denied(
                                                                                code == 401
                                                                                                || code
                                                                                                        == 403
                                                                                        ? code
                                                                                        : 503)));
                                            }
                                            return response.bodyToMono(Decision.class)
                                                    .switchIfEmpty(Mono.error(new Denied(503)));
                                        })
                                .timeout(Duration.ofMillis(750))
                                .flatMap(
                                        decision -> {
                                            long elapsed =
                                                    TimeUnit.NANOSECONDS.toMillis(
                                                            System.nanoTime() - start);
                                            if (!digest(token).equals(decision.credentialDigest())
                                                    || !digest(method + "\n" + path + "\nGATEWAY")
                                                            .equals(decision.contextDigest())
                                                    || decision.validForMillis() <= elapsed
                                                    || decision.validForMillis() > 1000
                                                    || elapsed >= 750) {
                                                return Mono.error(new Denied(503));
                                            }
                                            return Mono.just(
                                                    start
                                                            + TimeUnit.MILLISECONDS.toNanos(
                                                                    decision.validForMillis()));
                                        })
                                .onErrorMap(e -> e instanceof Denied ? e : new Denied(503));
                    } catch (RuntimeException e) {
                        return Mono.error(new Denied(503));
                    }
                });
    }

    static String digest(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Digest unavailable");
        }
    }

    @PreDestroy
    public void close() {
        pool.dispose();
    }
}
