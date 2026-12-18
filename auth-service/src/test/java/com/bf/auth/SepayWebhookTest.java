package com.bf.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bf.auth.client.SepayClient;
import com.bf.auth.client.SepayClient.Transaction;
import com.bf.auth.config.SepayProperties;
import com.bf.auth.config.SepayProperties.Connection;
import com.bf.auth.service.impl.SepayServiceImpl;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class SepayWebhookTest {
    private static final UUID TENANT = UUID.randomUUID();

    private static final UUID BRANCH = UUID.randomUUID();

    private static final UUID BANK = UUID.randomUUID();

    private static final String SECRET = "test-only-sepay-webhook-signing-secret";

    private static final Connection CONNECTION = new Connection(
            "970415", "VietinBank", "00123456", null, BANK, false, SECRET, "fixture-api-token");

    private static final SepayProperties SETTINGS = new SepayProperties(Map.of(TENANT + ":" + BRANCH, CONNECTION));

    private static final String EVENT = """
            { "id": 123, "gateway": "VietinBank", "accountNumber": "00123456",
              "content": "SEVQR S123456789012", "transferAmount": 1000, "transferType": "in",
              "transactionDate": "2026-12-18 11:00:00", "referenceCode": "BANK-REF", "description":"Có tiền" }
            """;

    @Test
    void verifiesOriginalBytesAndScopesCreditsBeforeForwarding() throws Exception {
        var service = new SepayServiceImpl(SETTINGS, mock(SepayClient.class));
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        var credit = service.authenticate(TENANT, BRANCH, timestamp, signature(timestamp, EVENT), bytes(EVENT))
                .orElseThrow();
        assertThat(credit.reference()).isEqualTo("S123456789012");
        assertThat(credit.amount()).isEqualTo(1000L);
        assertThat(credit.bankReference()).isEqualTo("sepay:BANK-REF");
        assertThat(Instant.ofEpochMilli(credit.transactionTime())).isEqualTo("2026-12-18T04:00:00Z");

        String wrongAccount = EVENT.replace("00123456", "00123333");
        assertThat(service.authenticate(TENANT, BRANCH, timestamp, signature(timestamp, wrongAccount),
                bytes(wrongAccount))).isEmpty();
        assertThatThrownBy(() -> service.authenticate(TENANT, BRANCH, timestamp, signature(timestamp, EVENT),
                bytes(wrongAccount))).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.authenticate(TENANT, UUID.randomUUID(), timestamp, signature(timestamp, EVENT),
                bytes(EVENT))).isInstanceOf(ResponseStatusException.class);
        String stale = Long.toString(Instant.now().minusSeconds(301).getEpochSecond());
        assertThatThrownBy(() -> service.authenticate(TENANT, BRANCH, stale, signature(stale, EVENT), bytes(EVENT)))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void createsQrForChosenAccountAndUsesTheSameBankReferenceWhenLookingUpCredits() {
        var service = new SepayServiceImpl(SETTINGS, new SepayClient());
        var qr = service.generate(CONNECTION, "970415", "00123456", "T123456789012", 1000);
        assertThat(URI.create(qr.qrCode()).getQuery()).contains("bank=970415", "acc=00123456",
                "des=SEVQR T123456789012");
        assertThatThrownBy(() -> service.generate(CONNECTION, "970415", "00444", "T123456789012", 1000))
                .isInstanceOf(ResponseStatusException.class);

        var client = mock(SepayClient.class);
        when(client.lookup(CONNECTION, "S123456789012")).thenReturn(List.of(new Transaction("api-id", BANK,
                "00123456", null, "VietinBank", "in", "2026-12-18 11:00:00", 1000L,
                "SEVQR S123456789012", "BANK-REF")));
        var lookup = new SepayServiceImpl(SETTINGS, client);
        assertThat(lookup.lookup(TENANT, BRANCH, "970415", "00123456", "S123456789012"))
                .singleElement().satisfies(credit -> assertThat(credit.bankReference()).isEqualTo("sepay:BANK-REF"));
    }

    private static String signature(String timestamp, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(bytes(SECRET), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(bytes(timestamp + "." + body)));
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
