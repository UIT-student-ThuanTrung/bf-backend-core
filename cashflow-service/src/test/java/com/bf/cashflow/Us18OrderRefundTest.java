package com.bf.cashflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class Us18OrderRefundTest {

    private static final OrderPaymentStore.Replay ABSENT = new OrderPaymentStore.Replay(false, false);
    private static final OrderPaymentStore.Replay MATCH = new OrderPaymentStore.Replay(true, true);
    private static final OrderPaymentStore.Replay CONFLICT = new OrderPaymentStore.Replay(true, false);

    private final String secret = "order-secret-123";
    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID shiftId = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();
    private final UUID refundId = UUID.randomUUID();
    private final UUID eventId = UUID.randomUUID();

    private CashShiftStore shifts;
    private OrderPaymentStore store;
    private CashShiftService service;

    @BeforeEach
    void setUp() {
        shifts = mock(CashShiftStore.class);
        store = mock(OrderPaymentStore.class);
        service = new CashShiftService(shifts, store);
        when(store.refundEventReplay(any())).thenReturn(ABSENT);
        when(store.refundReplay(any())).thenReturn(ABSENT);
        when(store.insertRefundInbox(any())).thenReturn(1);
        when(store.insertRefundCashbook(any())).thenReturn(1);
    }

    @Test
    void firstRefundRecordsInboxAndCashbookOutflowInExactFund() {
        service.recordOrderRefund(
                tenantId, branchId, shiftId, orderId, refundId, eventId, "VIETQR",
                new BigDecimal("120000"), "{}");

        var expected = new OrderPaymentStore.Posting(
                tenantId, branchId, shiftId, refundId, eventId, "BANK",
                new BigDecimal("120000"), "{}");
        var sequence = inOrder(store);
        sequence.verify(store).prepareRefund(expected);
        sequence.verify(store).refundEventReplay(expected);
        sequence.verify(store).refundReplay(expected);
        sequence.verify(store).insertRefundInbox(expected);
        sequence.verify(store).insertRefundCashbook(expected);
        sequence.verifyNoMoreInteractions();
        verifyNoInteractions(shifts);
    }

    @Test
    void exactRefundReplayDoesNotDuplicateCashbookOutflow() {
        when(store.refundEventReplay(any())).thenReturn(MATCH);
        when(store.refundReplay(any())).thenReturn(MATCH);
        when(store.insertRefundInbox(any())).thenReturn(0);

        service.recordOrderRefund(
                tenantId, branchId, shiftId, orderId, refundId, eventId, "CASH",
                new BigDecimal("50000"), "{}");

        verify(store).insertRefundInbox(any());
        verify(store, never()).insertRefundCashbook(any());
    }

    @Test
    void conflictingRefundPayloadThrowsConflictWithoutWritingOutflow() {
        when(store.refundEventReplay(any())).thenReturn(CONFLICT);

        assertThatThrownBy(() -> service.recordOrderRefund(
                tenantId, branchId, shiftId, orderId, refundId, eventId, "CASH",
                new BigDecimal("50000"), "{}"))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).insertRefundCashbook(any());
    }

    @Test
    void internalRefundEndpointAuthenticatesAndReturnsDurableAck() throws Exception {
        var mockService = mock(CashShiftService.class);
        var json = new JsonMapper();
        var controller = new InternalCashflowController(mockService, secret, json);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        String payload = String.format("""
                {
                    "eventId": "%s",
                    "tenantId": "%s",
                    "branchId": "%s",
                    "shiftId": "%s",
                    "orderId": "%s",
                    "refundId": "%s",
                    "paymentMethod": "CASH",
                    "amount": 150000,
                    "reason": "Customer requested refund"
                }
                """, eventId, tenantId, branchId, shiftId, orderId, refundId);

        mvc.perform(post("/internal/cashflow/refund")
                        .header("X-Internal-Secret", "wrong-secret")
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId)
                        .contentType("application/json")
                        .content(payload))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/internal/cashflow/refund")
                        .header("X-Internal-Secret", secret)
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId)
                        .contentType("application/json")
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.eventId").value(eventId.toString()))
                .andExpect(jsonPath("$.data.durable").value(true));

        verify(mockService).recordOrderRefund(
                eq(tenantId), eq(branchId), eq(shiftId), eq(orderId), eq(refundId),
                eq(eventId), eq("CASH"), eq(new BigDecimal("150000")), anyString());
    }
}
