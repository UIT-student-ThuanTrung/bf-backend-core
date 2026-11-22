package com.bf.table.config;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebSocketJwtConfigTest {
    private Keys keys;
    private JwtDecoder decoder;

    @BeforeEach
    void setup() throws Exception {
        keys = new Keys();
        decoder = new WebSocketJwtConfig().tableWebSocketJwtDecoder(Keys.ISSUER, keys.uri(), Keys.AUDIENCE);
    }

    @AfterEach
    void cleanup() {
        keys.close();
    }

    @Test
    void verifiesRealRsaSignatureAndCanonicalStaffScope() throws Exception {
        var jwt = decoder.decode(keys.token(builder -> { }));
        assertThat(jwt.getAudience()).containsExactly(Keys.AUDIENCE);
        assertThat(WebSocketAuthChannelInterceptor.identityFrom(jwt).tenantId()).isEqualTo(keys.tenant);
    }

    @Test
    void rejectsWrongSignatureAlgorithmMissingAndUnknownKid() throws Exception {
        RSAKey other = new RSAKeyGenerator(2048).keyID("other").generate();
        String wrongSignature = keys.token(builder -> { }, keys.header("one"), other);
        String unknownKid = keys.token(builder -> { }, keys.header("unknown"), keys.key);
        String missingKid = keys.token(builder -> { }, new JWSHeader(JWSAlgorithm.RS256), keys.key);
        String remoteKey = keys.token(builder -> { },
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("one")
                        .jwkURL(URI.create(keys.uri().replace("/jwks", "/untrusted"))).build(), keys.key);
        SignedJWT hmac = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), keys.claims().build());
        hmac.sign(new MACSigner(new byte[32]));
        for (String token : List.of(wrongSignature, unknownKid, missingKid, remoteKey,
                hmac.serialize(), new PlainJWT(keys.claims().build()).serialize(), "not-a-jwt")) {
            assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
        }
        assertThat(keys.untrustedRequests).hasValue(0);
    }

    @Test
    void rejectsWrongIssuerAudienceAndTokenKinds() throws Exception {
        List<Consumer<JWTClaimsSet.Builder>> changes = List.of(
                builder -> builder.issuer("other"),
                builder -> builder.audience("other"),
                builder -> builder.audience(List.of()),
                builder -> builder.claim("is_platform_admin", true),
                builder -> builder.claim("is_support_access", true));
        for (Consumer<JWTClaimsSet.Builder> change : changes) {
            String token = keys.token(change);
            assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
        }
    }

    @Test
    void expiryIsRequiredAndFutureNotBeforeIsDenied() throws Exception {
        List<Consumer<JWTClaimsSet.Builder>> changes = List.of(
                builder -> builder.expirationTime(null),
                builder -> builder.expirationTime(Date.from(Instant.now().minusSeconds(1))),
                builder -> builder.notBeforeTime(Date.from(Instant.now().plusSeconds(120))));
        for (Consumer<JWTClaimsSet.Builder> change : changes) {
            String token = keys.token(change);
            assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
        }
    }

    @Test
    void scopeClaimsAreMandatoryTypedCanonicalUuids() throws Exception {
        List<Consumer<JWTClaimsSet.Builder>> changes = List.of(
                builder -> builder.subject(null),
                builder -> builder.subject("1-1-1-1-1"),
                builder -> builder.claim("tenant_id", null),
                builder -> builder.claim("branch_id", null),
                builder -> builder.claim("branch_id", 12),
                builder -> builder.claim("tenant_id", "bad"),
                builder -> builder.claim("tenant_id", null).claim("tenantId", keys.tenant.toString()));
        for (Consumer<JWTClaimsSet.Builder> change : changes) {
            String token = keys.token(change);
            assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
        }
    }

    @Test
    void coldJwksOutageFailsClosed() throws Exception {
        keys.available.set(false);
        String token = keys.token(builder -> { });
        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void newlyPublishedKidCanBeLoadedFromTheTrustedJwksOnly() throws Exception {
        decoder.decode(keys.token(builder -> { }));
        RSAKey rotated = new RSAKeyGenerator(2048).keyID("rotated").generate();
        keys.published.set(new JWKSet(List.of(keys.key.toPublicJWK(), rotated.toPublicJWK())));
        String token = keys.token(builder -> { }, keys.header("rotated"), rotated);
        assertThat(decoder.decode(token).getSubject()).isEqualTo(keys.user.toString());
    }

    @Test
    void missingTrustAndCredentialBearingOrNonHttpJwksUrisAreRejected() {
        WebSocketJwtConfig config = new WebSocketJwtConfig();
        assertThatThrownBy(() -> config.tableWebSocketJwtDecoder("", keys.uri(), Keys.AUDIENCE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> config.tableWebSocketJwtDecoder(Keys.ISSUER, "", Keys.AUDIENCE))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> config.tableWebSocketJwtDecoder(Keys.ISSUER, keys.uri(), ""))
                .isInstanceOf(IllegalArgumentException.class);
        for (String uri : List.of("file:///keys", "http://user:pass@localhost/keys",
                "http://localhost/keys?secret=example", "http://localhost/keys#fragment")) {
            assertThatThrownBy(() -> config.tableWebSocketJwtDecoder(Keys.ISSUER, uri, Keys.AUDIENCE))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    /** Ephemeral test issuer: only public keys are served; not a real Auth service. */
    static final class Keys implements AutoCloseable {
        static final String ISSUER = "test-table-issuer";
        static final String AUDIENCE = "bf-table-ws";
        final UUID tenant = UUID.randomUUID();
        final UUID branch = UUID.randomUUID();
        final UUID user = UUID.randomUUID();
        final RSAKey key;
        final AtomicReference<JWKSet> published;
        final AtomicBoolean available = new AtomicBoolean(true);
        final AtomicInteger untrustedRequests = new AtomicInteger();
        private final HttpServer server;

        Keys() throws Exception {
            key = new RSAKeyGenerator(2048).keyID("one").generate();
            published = new AtomicReference<>(new JWKSet(key.toPublicJWK()));
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/jwks", exchange -> {
                byte[] body = published.get().toString().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(available.get() ? 200 : 503, body.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(body);
                } finally {
                    exchange.close();
                }
            });
            server.createContext("/untrusted", exchange -> {
                untrustedRequests.incrementAndGet();
                exchange.sendResponseHeaders(403, -1);
                exchange.close();
            });
            server.start();
        }

        String uri() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/jwks";
        }

        JWSHeader header(String kid) {
            return new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).keyID(kid).build();
        }

        JWTClaimsSet.Builder claims() {
            Instant now = Instant.now();
            return new JWTClaimsSet.Builder().issuer(ISSUER).audience(AUDIENCE).subject(user.toString())
                    .issueTime(Date.from(now.minusSeconds(10))).expirationTime(Date.from(now.plusSeconds(300)))
                    .claim("tenant_id", tenant.toString()).claim("branch_id", branch.toString());
        }

        String token(Consumer<JWTClaimsSet.Builder> changes) throws Exception {
            return token(changes, header("one"), key);
        }

        String token(Consumer<JWTClaimsSet.Builder> changes, JWSHeader header, RSAKey signingKey) throws Exception {
            JWTClaimsSet.Builder builder = claims();
            changes.accept(builder);
            SignedJWT jwt = new SignedJWT(header, builder.build());
            jwt.sign(new RSASSASigner(signingKey));
            return jwt.serialize();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
