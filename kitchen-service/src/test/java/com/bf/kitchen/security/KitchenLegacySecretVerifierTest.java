package com.bf.kitchen.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.bf.common.exception.UnauthorizedException;
import com.bf.kitchen.print.controller.InternalPrintJobController;
import com.bf.kitchen.print.service.PrintJobService;
import org.junit.jupiter.api.Test;

class KitchenLegacySecretVerifierTest {
    @Test
    void acceptsEitherConfiguredSecretAndRejectsMissingOrIncorrectValues() {
        var verifier = new KitchenLegacySecretVerifier("test-gateway", "test-order");

        assertThat(verifier.isAuthorized("test-gateway")).isTrue();
        assertThat(verifier.isAuthorized("test-order")).isTrue();
        assertThat(verifier.isAuthorized("wrong")).isFalse();
        assertThat(verifier.isAuthorized(null)).isFalse();
        assertThat(verifier.isAuthorized(" ")).isFalse();
    }

    @Test
    void printControllerRejectsRequestsWhenNeitherSecretIsConfigured() {
        var verifier = new KitchenLegacySecretVerifier("", " ");
        var service = mock(PrintJobService.class);
        var controller = new InternalPrintJobController(service, verifier);

        assertThatThrownBy(() -> controller.createOrderPrintJob(null, null, null, null))
                .isInstanceOf(UnauthorizedException.class);
        assertThat(verifier.isAuthorized("anything")).isFalse();
        verifyNoInteractions(service);
    }
}
