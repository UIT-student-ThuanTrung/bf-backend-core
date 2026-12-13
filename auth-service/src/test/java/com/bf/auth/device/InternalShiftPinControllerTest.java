package com.bf.auth.device;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.service.ShiftApprovalPinService;
import com.bf.common.multitenancy.TenantContextHolder;

import org.junit.jupiter.api.Test;

import java.util.UUID;

class InternalShiftPinControllerTest {
    @Test
    void onlyVerifiedBranchActorCanConfirmAndVarianceKeepsTheStoredCloser() {
        var pins = mock(ShiftApprovalPinService.class);
        var devices = mock(PosDeviceService.class);
        var caller = UUID.randomUUID().toString();
        var controller = new InternalShiftPinController(pins, devices, caller);
        var tenant = UUID.randomUUID();
        var branch = UUID.randomUUID();
        var actor = UUID.randomUUID();
        var closer = UUID.randomUUID();
        var count =
                new ShiftPinApi.Verification(
                        UUID.randomUUID(), null, "1234", "Handover");
        var approval =
                new ShiftPinApi.Verification(
                        count.shiftId(), closer, "1234", "Reviewed");
        when(devices.current("session"))
                .thenReturn(new PosDeviceApi.Context(actor, tenant, branch, null));
        try {
            TenantContextHolder.setTenantId(tenant);
            TenantContextHolder.setBranchId(UUID.randomUUID());
            assertThatThrownBy(() -> controller.verify("session", "wrong", count))
                    .isInstanceOf(IdentityOperationException.class);
            verifyNoInteractions(devices);
            assertThatThrownBy(() -> controller.verify("session", caller, count))
                    .isInstanceOf(IdentityOperationException.class);
            verifyNoInteractions(pins);
            TenantContextHolder.setBranchId(branch);
            controller.verify("session", caller, count);
            verify(pins).verifyForceClose(actor, "1234", "Handover");
            controller.verify("session", caller, approval);
            verify(pins).verifyVariance(actor, closer, "1234");
            verifyNoMoreInteractions(pins);
        } finally {
            TenantContextHolder.clear();
        }
    }
}
