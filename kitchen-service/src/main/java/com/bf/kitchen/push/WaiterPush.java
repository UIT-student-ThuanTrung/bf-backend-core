package com.bf.kitchen.push;

import com.bf.common.exception.BadRequestException;
import com.bf.kitchen.repository.KitchenTicketItemRepository;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
public class WaiterPush {
    private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> PROVIDERS = Set.of(
            "fcm.googleapis.com", "updates.push.services.mozilla.com", "web.push.apple.com");
    private final Map<URI, Lease> leases = new HashMap<>();
    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(3)).build();
    private final String publicKey;
    private final String subject;
    private final PrivateKey signingKey;
    private final KitchenTicketItemRepository items;

    private record Lease(UUID tenant, UUID branch, UUID actor, Instant until, Map<UUID, UUID> lines) {}

    public WaiterPush(
            KitchenTicketItemRepository items,
            @Value("${kitchen.push.public-key:}") String publicKey,
            @Value("${kitchen.push.private-key:}") String privateKey,
            @Value("${kitchen.push.subject:}") String subject) {
        this.publicKey = publicKey;
        this.subject = subject;
        this.items = items;
        PrivateKey key = null;
        if (!privateKey.isBlank() && subject.startsWith("mailto:") && publicKey.matches("B[A-P][A-Za-z0-9_-]{85}")) {
            try {
                key = KeyFactory.getInstance("EC").generatePrivate(
                        new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateKey)));
            } catch (GeneralSecurityException | IllegalArgumentException invalid) {
                key = null;
            }
        }
        this.signingKey = key;
    }

    public boolean enabled() {
        return signingKey != null;
    }

    String publicKey() {
        return enabled() ? publicKey : "";
    }

    URI validate(String endpoint) {
        if (enabled() && endpoint.matches("https://[a-z.]+/[A-Za-z0-9_:/=-]+")) {
            URI uri;
            try {
                uri = URI.create(endpoint);
            } catch (IllegalArgumentException invalid) {
                throw new BadRequestException("Invalid subscription");
            }
            if (uri.getHost() != null && PROVIDERS.contains(uri.getHost())
                    && (!uri.getHost().equals("fcm.googleapis.com") || uri.getPath().startsWith("/fcm/send/"))
                    && (!uri.getHost().equals("updates.push.services.mozilla.com") || uri.getPath().startsWith("/wpush/"))) {
                return uri;
            }
        }
        throw new BadRequestException("Invalid subscription");
    }

    synchronized void replace(URI endpoint, UUID tenant, UUID branch, UUID actor, Map<UUID, UUID> lines) {
        Instant now = Instant.now();
        leases.values().removeIf(l -> !l.until().isAfter(now));
        var old = leases.get(endpoint);
        if (old != null && (!actor.equals(old.actor()) || !tenant.equals(old.tenant()) || !branch.equals(old.branch()))) {
            throw new BadRequestException("Subscription in use");
        }
        if (lines.isEmpty()) {
            leases.remove(endpoint);
        } else {
            leases.put(endpoint, new Lease(tenant, branch, actor, now.plusSeconds(120), new HashMap<>(lines)));
        }
    }

    public void completed(KitchenRealtimeEvent event) {
        var item = items.findByIdAndTenantIdAndBranchId(
                event.getTicketItemId(), event.getTenantId(), event.getBranchId()).orElse(null);
        if (item != null) {
            deliver(event, item.getServingTableId() == null ? item.getTicket().getTableId() : item.getServingTableId());
        }
    }

    synchronized void deliver(KitchenRealtimeEvent event, UUID table) {
        if (table == null || !"DONE".equals(event.getStatus()) || !"ITEM_STATUS_CHANGED".equals(event.getEventType())) {
            return;
        }
        Instant now = Instant.now();
        leases.values().removeIf(l -> !l.until().isAfter(now));
        leases.forEach((endpoint, lease) -> {
            if (lease.tenant().equals(event.getTenantId()) && lease.branch().equals(event.getBranchId())
                    && lease.lines().remove(event.getTicketItemId(), table)) {
                try {
                    send(request(endpoint, now));
                } catch (Exception unavailable) {
                    // Delivery is best effort. A committed kitchen transition must never be retried for push.
                    return;
                }
            }
        });
    }

    void send(HttpRequest request) {
        http.sendAsync(request, HttpResponse.BodyHandlers.discarding());
    }

    HttpRequest request(URI endpoint, Instant now) throws Exception {
        String header = URL.encodeToString(JSON.writeValueAsBytes(Map.of("typ", "JWT", "alg", "ES256")));
        String claims = URL.encodeToString(JSON.writeValueAsBytes(Map.of(
                "aud", "https://" + endpoint.getHost(), "exp", now.plusSeconds(300).getEpochSecond(), "sub", subject)));
        String message = header + "." + claims;
        Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
        signer.initSign(signingKey);
        signer.update(message.getBytes(StandardCharsets.US_ASCII));
        String token = message + "." + URL.encodeToString(signer.sign());
        return HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(5))
                .header("TTL", "30").header("Authorization", "vapid t=" + token + ", k=" + publicKey)
                .POST(HttpRequest.BodyPublishers.noBody()).build();
    }
}
