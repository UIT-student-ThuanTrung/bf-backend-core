package com.bf.kitchen.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.bf.common.exception.BadRequestException;
import com.bf.kitchen.repository.KitchenTicketItemRepository;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;

import org.junit.jupiter.api.Test;

import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

class WaiterPushTest {
    @Test
    void scopedEmptyWakeupIsSignedOnceAndRevocable() throws Exception {
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        var keys = generator.generateKeyPair();
        var raw = keys.getPublic().getEncoded();
        String publicKey = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(Arrays.copyOfRange(raw, raw.length - 65, raw.length));
        var sent = new ArrayList<HttpRequest>();
        var push = new WaiterPush(mock(KitchenTicketItemRepository.class), publicKey,
                Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()), "mailto:test@example.invalid") {
            @Override
            void send(HttpRequest request) {
                sent.add(request);
            }
        };
        var endpoint = push.validate("https://fcm.googleapis.com/fcm/send/fixture");
        for (String invalid : List.of("http://fcm.googleapis.com/fcm/send/a", "https://example.invalid/wpush/a",
                "https://fcm.googleapis.com/other", "https://fcm.googleapis.com.example.invalid/fcm/send/a")) {
            assertThatThrownBy(() -> push.validate(invalid)).isInstanceOf(BadRequestException.class);
        }
        var tenant = UUID.randomUUID();
        var branch = UUID.randomUUID();
        var actor = UUID.randomUUID();
        var item = UUID.randomUUID();
        var table = UUID.randomUUID();
        push.replace(endpoint, tenant, branch, actor, Map.of(item, table));
        assertThatThrownBy(() -> push.replace(endpoint, tenant, branch, UUID.randomUUID(), Map.of()))
                .isInstanceOf(BadRequestException.class);
        var event = KitchenRealtimeEvent.builder().tenantId(tenant).branchId(branch)
                .eventType("ITEM_STATUS_CHANGED").ticketItemId(item).status("DONE").build();
        push.deliver(event, UUID.randomUUID());
        assertThat(sent).isEmpty();
        push.deliver(event, table);
        push.deliver(event, table);
        assertThat(sent).hasSize(1);
        var request = sent.getFirst();
        assertThat(request.bodyPublisher().orElseThrow().contentLength()).isZero();
        var jwt = request.headers().firstValue("Authorization").orElseThrow().split(",")[0].substring(8);
        int last = jwt.lastIndexOf('.');
        var verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(keys.getPublic());
        verifier.update(jwt.substring(0, last).getBytes(StandardCharsets.US_ASCII));
        assertThat(verifier.verify(Base64.getUrlDecoder().decode(jwt.substring(last + 1)))).isTrue();
        push.replace(endpoint, tenant, branch, actor, Map.of(item, table));
        push.replace(endpoint, tenant, branch, actor, Map.of());
        push.deliver(event, table);
        assertThat(sent).hasSize(1);
    }
}
