package com.bf.auth.device;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.service.ShiftApprovalPinService;
import com.bf.auth.service.ShiftApprovalPinService.Decision;
import com.bf.common.multitenancy.TenantContextHolder;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

class InternalItemPinControllerTest {
    @Test
    void boundDeviceAndCallerRequiredBeforeVerifyingReviewer() {
        var pins = mock(ShiftApprovalPinService.class);
        var devices = mock(PosDeviceService.class);
        var caller = UUID.randomUUID().toString();
        var api = new InternalItemPinController(pins, devices, UUID.randomUUID().toString(), caller);
        var tenant = UUID.randomUUID();
        var branch = UUID.randomUUID();
        var actor = UUID.randomUUID();
        var pos = UUID.randomUUID();
        var reviewer = UUID.randomUUID();
        var request = UUID.randomUUID();
        var check = new ItemPinApi.Check(request, pos, reviewer, "1234");
        assertThat(check.toString()).doesNotContain("1234");
        var device =
                new PosDeviceApi.Device(
                        pos, tenant, branch, "A", "POS", "ACTIVE", actor, Instant.now(), null, null);
        try {
            TenantContextHolder.setTenantId(tenant);
            TenantContextHolder.setBranchId(branch);
            assertThatThrownBy(() -> api.verify("session", null, check))
                    .isInstanceOf(IdentityOperationException.class);
            verifyNoInteractions(devices);
            when(devices.current("session"))
                    .thenReturn(new PosDeviceApi.Context(actor, tenant, branch, null))
                    .thenReturn(new PosDeviceApi.Context(actor, tenant, branch, device));
            assertThatThrownBy(() -> api.verify("session", caller, check))
                    .isInstanceOf(IdentityOperationException.class);
            var other =
                    new ItemPinApi.Check(request, UUID.randomUUID(), reviewer, "1234");
            assertThatThrownBy(() -> api.verify("session", caller, other))
                    .isInstanceOf(IdentityOperationException.class);
            TenantContextHolder.setBranchId(UUID.randomUUID());
            assertThatThrownBy(() -> api.verify("session", caller, check))
                    .isInstanceOf(IdentityOperationException.class);
            verifyNoInteractions(pins);
            TenantContextHolder.setBranchId(branch);
            when(pins.verifyItemChange(reviewer, actor, "1234"))
                    .thenReturn(Decision.ITEM_CHANGE_VERIFIED);
            assertThat(api.verify("session", caller, check).data())
                    .isEqualTo(
                            new ItemPinApi.Result(
                                    request, tenant, branch, pos, actor, reviewer,
                                    Decision.ITEM_CHANGE_VERIFIED));
        } finally {
            TenantContextHolder.clear();
        }
    }
}
