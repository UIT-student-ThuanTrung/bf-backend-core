package com.bf.auth.device;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.bf.auth.exception.IdentityOperationException;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

class TakeawayServiceTest {
    private final UUID branch = UUID.randomUUID();

    private TakeawayService.TakeawayChange input(String zone, long first, long last, boolean publish, Integer days) {
        return new TakeawayService.TakeawayChange(
                branch, null, true, zone, LocalTime.of(5, 0), first, last,
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2099-01-01T00:00:00Z"),
                publish, days);
    }

    @Test
    void explicitRangeAndPrivacy() {
        input("Asia/Ho_Chi_Minh", 1, 999, false, null).validate();
        input("UTC", 20, 200, true, 1).validate();
        input("UTC", 20, 200, true, 7).validate();
        for (var bad : List.of(
                input("unknown", 1, 5, false, null),
                input("UTC", 0, 20, false, null),
                input("UTC", 3, 2, false, null),
                input("UTC", 3, 10000000000L, false, null),
                input("UTC", 1, 20, true, null),
                input("UTC", 1, 20, true, 0),
                input("UTC", 1, 20, true, 8),
                input("UTC", 1, 20, false, 3))) {
            assertThatThrownBy(bad::validate).isInstanceOf(IdentityOperationException.class);
        }
    }

    @Test
    void missingOrSharedCredentialNeverReadsPolicy() {
        var service = mock(TakeawayService.class);
        String gateway = UUID.randomUUID().toString();
        for (var credential : List.of("", gateway, UUID.randomUUID().toString())) {
            var receiver = new OrderTakeawayController(service, credential, gateway);
            assertThatThrownBy(() -> receiver.policy(gateway, UUID.randomUUID(), branch))
                    .isInstanceOf(IdentityOperationException.class);
        }
        verifyNoInteractions(service);
    }
}
