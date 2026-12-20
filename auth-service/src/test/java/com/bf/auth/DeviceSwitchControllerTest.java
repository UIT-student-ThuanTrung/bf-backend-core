package com.bf.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bf.auth.controller.DeviceSwitchController;
import com.bf.auth.controller.DeviceSwitchController.SwitchRequest;
import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.ShiftApprovalPinService;
import com.bf.auth.service.ShiftApprovalPinService.Decision;
import com.bf.auth.service.TokenRevocationService;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.UUID;

class DeviceSwitchControllerTest {
    private final ShiftApprovalPinService pins = mock(ShiftApprovalPinService.class);
    private final TokenRevocationService tokens = mock(TokenRevocationService.class);
    private final DeviceSwitchController controller = new DeviceSwitchController(pins, tokens);
    private final SwitchRequest input = new SwitchRequest(UUID.randomUUID(), "1234");
    private final MockHttpServletRequest request = new MockHttpServletRequest();

    @Test
    void rejectsMissingSessionOrWrongPurposeWithoutRevocation() {
        assertThatThrownBy(() -> controller.approveDeviceSwitch(input, request))
                .isInstanceOf(RevocationOperationException.class);
        verifyNoInteractions(pins);
        request.addHeader("Authorization", "Bearer current");
        for (var decision : new Decision[] {Decision.LOCKED, Decision.DENIED, Decision.DISCOUNT_VERIFIED}) {
            when(pins.verifyDeviceSwitch(input.approverId(), input.pin())).thenReturn(decision);
            assertThatThrownBy(() -> controller.approveDeviceSwitch(input, request))
                    .isInstanceOf(RevocationOperationException.class);
        }
        verifyNoInteractions(tokens);
    }

    @Test
    void revokesOnlyTheCurrentTokenAfterApproval() {
        request.addHeader("Authorization", "Bearer current");
        when(pins.verifyDeviceSwitch(input.approverId(), input.pin())).thenReturn(Decision.DEVICE_SWITCH_VERIFIED);
        assertThat(controller.approveDeviceSwitch(input, request).getStatusCode().value()).isEqualTo(200);
        verify(tokens).revokeToken("current");
        assertThat(input.toString()).doesNotContain(input.pin());
    }
}
