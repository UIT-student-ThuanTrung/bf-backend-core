package com.bf.cashflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bf.common.exception.ConflictException;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;

class ReceiptExpenseHttpTest {
    String input =
            "{\"schemaVersion\":1,\"eventId\":\"11111111-1111-4111-8111-111111111111\","
                    + "\"tenantId\":\"22222222-2222-4222-8222-222222222222\","
                    + "\"branchId\":\"33333333-3333-4333-8333-333333333333\","
                    + "\"receiptId\":\"44444444-4444-4444-8444-444444444444\","
                    + "\"fund\":\"CASH\",\"amount\":100}";

    @Test
    void rejectsMissingIdentityAndZeroAmount() throws Exception {
        var service = mock(ReceiptExpenseService.class);
        var mvc =
                MockMvcBuilders.standaloneSetup(
                                new ReceiptExpenseController(service, "test-only-cashflow"))
                        .build();
        mvc.perform(
                        post("/internal/receipt-expenses")
                                .contentType("application/json")
                                .content(input))
                .andExpect(status().isUnauthorized());
        mvc.perform(
                        post("/internal/receipt-expenses")
                                .header("X-Inventory-Secret", "test-only-cashflow")
                                .contentType("application/json")
                                .content(input.replace("\"amount\":100", "\"amount\":0")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void authenticatedValidExpenseIsAcknowledgedOnlyAfterServiceReturns() throws Exception {
        var service = mock(ReceiptExpenseService.class);
        var mvc =
                MockMvcBuilders.standaloneSetup(
                                new ReceiptExpenseController(service, "test-only-cashflow"))
                        .build();
        mvc.perform(
                        post("/internal/receipt-expenses")
                                .header("X-Inventory-Secret", "test-only-cashflow")
                                .contentType("application/json")
                                .content(input))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
        verify(service).receive(any());
    }

    @Test
    void existingConflictAdaptersPreserveExactReceiptEnvelope() throws Exception {
        String reason = "Expense payload conflicts with original receipt";
        var json = JsonMapper.builder().build();
        Map<String, Object> baseline = null;
        for (RuntimeException failure :
                List.of(
                        new ResponseStatusException(HttpStatus.CONFLICT, reason),
                        new ConflictException(reason))) {
            var service = mock(ReceiptExpenseService.class);
            doThrow(failure).when(service).receive(any());
            var mvc =
                    MockMvcBuilders.standaloneSetup(
                                    new ReceiptExpenseController(service, "test-only-cashflow"))
                            .setControllerAdvice(new GlobalExceptionHandler())
                            .build();
            var response =
                    mvc.perform(
                                    post("/internal/receipt-expenses")
                                            .header("X-Inventory-Secret", "test-only-cashflow")
                                            .contentType("application/json")
                                            .content(input))
                            .andExpect(status().isConflict())
                            .andExpect(jsonPath("$.success").value(false))
                            .andExpect(jsonPath("$.code").value(409))
                            .andExpect(jsonPath("$.message").value(reason))
                            .andExpect(jsonPath("$.data").doesNotExist())
                            .andExpect(jsonPath("$.errors").doesNotExist())
                            .andExpect(jsonPath("$.timestamp").isString())
                            .andReturn()
                            .getResponse();
            Map<String, Object> body = json.readValue(response.getContentAsString(), Map.class);
            Instant.parse(body.remove("timestamp").toString());
            if (baseline == null) {
                baseline = body;
            } else {
                assertThat(body).isEqualTo(baseline);
            }
            verify(service).receive(any());
        }
    }

    @Test
    void nonBusinessFailuresKeepTheirOwnExistingAdviceMapping() throws Exception {
        var failures =
                List.of(
                        new DataIntegrityViolationException("owned constraint control"),
                        new IllegalStateException("Cashflow runtime cannot bypass RLS"),
                        new RuntimeException("owned unhandled fault"));
        var messages =
                List.of(
                        "Database constraint violation: duplicate record or invalid reference",
                        "Cashflow runtime cannot bypass RLS",
                        "An unexpected error occurred. Please try again later.");
        int[] codes = {409, 400, 500};
        for (int i = 0; i < failures.size(); i++) {
            var service = mock(ReceiptExpenseService.class);
            doThrow(failures.get(i)).when(service).receive(any());
            var mvc =
                    MockMvcBuilders.standaloneSetup(
                                    new ReceiptExpenseController(service, "test-only-cashflow"))
                            .setControllerAdvice(new GlobalExceptionHandler())
                            .build();
            mvc.perform(
                            post("/internal/receipt-expenses")
                                    .header("X-Inventory-Secret", "test-only-cashflow")
                                    .contentType("application/json")
                                    .content(input))
                    .andExpect(status().is(codes[i]))
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.code").value(codes[i]))
                    .andExpect(jsonPath("$.message").value(messages.get(i)));
        }
    }

    @Test
    void blankConfiguredCredentialFailsBeforeAnyServiceUse() {
        var service = mock(ReceiptExpenseService.class);
        assertThatThrownBy(() -> new ReceiptExpenseController(service, ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Inventory service credential required");
        verifyNoInteractions(service);
    }
}
