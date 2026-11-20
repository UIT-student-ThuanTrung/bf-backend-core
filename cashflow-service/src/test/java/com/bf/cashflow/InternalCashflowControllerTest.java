package com.bf.cashflow;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InternalCashflowControllerTest {

    private final String secret = "order-secret-123";
    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID shiftId = UUID.randomUUID();

    @Test
    void rejectsMissingOrInvalidSecret() throws Exception {
        var service = mock(CashShiftService.class);
        var json = new tools.jackson.databind.json.JsonMapper();
        var controller = new InternalCashflowController(service, secret, json);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        mvc.perform(post("/internal/cashflow/verify-shift")
                        .contentType("application/json")
                        .content("{\"shiftId\":\"" + shiftId + "\"}"))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/internal/cashflow/verify-shift")
                        .header("X-Internal-Secret", "wrong-secret")
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId)
                        .contentType("application/json")
                        .content("{\"shiftId\":\"" + shiftId + "\"}"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(service);
    }

    @Test
    void returnsOpenShiftWhenAuthorized() throws Exception {
        var service = mock(CashShiftService.class);
        var json = new tools.jackson.databind.json.JsonMapper();
        var view = new CashShiftService.ShiftView(
                shiftId, tenantId, branchId, "OPEN",
                UUID.randomUUID(), Instant.now(), null, null,
                BigDecimal.ZERO, null
        );
        when(service.verifyShift(tenantId, branchId, shiftId)).thenReturn(view);

        var controller = new InternalCashflowController(service, secret, json);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        mvc.perform(post("/internal/cashflow/verify-shift")
                        .header("X-Internal-Secret", secret)
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId)
                        .contentType("application/json")
                        .content("{\"shiftId\":\"" + shiftId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.shiftId").value(shiftId.toString()))
                .andExpect(jsonPath("$.data.status").value("OPEN"));

        verify(service).verifyShift(tenantId, branchId, shiftId);
    }

    @Test
    void receivesOrderPaymentAndReturnsDurableAck() throws Exception {
        var service = mock(CashShiftService.class);
        var json = new tools.jackson.databind.json.JsonMapper();
        var controller = new InternalCashflowController(service, secret, json);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();

        String payload = String.format("""
                {
                    "eventId": "%s",
                    "tenantId": "%s",
                    "branchId": "%s",
                    "shiftId": "%s",
                    "orderId": "%s",
                    "paymentId": "%s",
                    "paymentMethod": "CASH",
                    "amount": 150000
                }
                """, eventId, tenantId, branchId, shiftId, orderId, paymentId);

        mvc.perform(post("/internal/cashflow/receive")
                        .header("X-Internal-Secret", secret)
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId)
                        .contentType("application/json")
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.eventId").value(eventId.toString()))
                .andExpect(jsonPath("$.data.durable").value(true));

        verify(service).recordOrderPayment(eq(tenantId), eq(branchId), eq(shiftId), eq(orderId), eq(paymentId),
                eq(eventId), eq("CASH"), eq(new BigDecimal("150000")), anyString());
    }
}
