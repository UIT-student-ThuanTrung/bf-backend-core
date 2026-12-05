package com.bf.cashflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

class CashShiftServiceTest {
    private static final OrderPaymentStore.Replay ABSENT =
            new OrderPaymentStore.Replay(false, false);
    private static final OrderPaymentStore.Replay MATCH = new OrderPaymentStore.Replay(true, true);
    private static final OrderPaymentStore.Replay CONFLICT =
            new OrderPaymentStore.Replay(true, false);
    private final UUID tenant = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final UUID shift = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();
    private final UUID payment = UUID.randomUUID();
    private final UUID event = UUID.randomUUID();
    private JdbcTemplate jdbc;
    private OrderPaymentStore store;
    private CashShiftService service;

    @BeforeEach
    void setup() {
        jdbc = mock(JdbcTemplate.class);
        store = mock(OrderPaymentStore.class);
        service = new CashShiftService(jdbc, store);
        when(store.eventReplay(any())).thenReturn(ABSENT);
        when(store.paymentReplay(any())).thenReturn(ABSENT);
        when(store.insertInbox(any())).thenReturn(1);
        when(store.insertCashbook(any())).thenReturn(1);
    }

    private void receive() {
        receive(payment, "CASH", new BigDecimal("100"));
    }

    private void receive(UUID id, String method, BigDecimal amount) {
        service.recordOrderPayment(tenant, branch, shift, order, id, event, method, amount, "{}");
    }

    private void assertConflict() {
        assertThatThrownBy(this::receive)
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        failure -> {
                            assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                            assertThat(failure.getReason())
                                    .isEqualTo("Order payment identity or payload conflicts");
                        });
        verify(store, never()).insertCashbook(any());
    }

    @Test
    void firstPaymentPreparesScopeAndLocksBeforeReadingAndPosting() {
        receive();
        var posting =
                new OrderPaymentStore.Posting(
                        tenant, branch, shift, payment, event, "CASH", new BigDecimal("100"), "{}");
        var sequence = inOrder(store);
        sequence.verify(store).prepare(posting);
        sequence.verify(store).eventReplay(posting);
        sequence.verify(store).paymentReplay(posting);
        sequence.verify(store).insertInbox(posting);
        sequence.verify(store).insertCashbook(posting);
        sequence.verifyNoMoreInteractions();
        verifyNoInteractions(jdbc);
    }

    @Test
    void exactReplayAcknowledgesExistingInboxWithoutPostingMoneyAgain() {
        when(store.eventReplay(any())).thenReturn(MATCH);
        when(store.paymentReplay(any())).thenReturn(MATCH);
        when(store.insertInbox(any())).thenReturn(0);
        receive();
        verify(store).insertInbox(any());
        verify(store, never()).insertCashbook(any());
    }

    @Test
    void matchingAliasAddsInboxIdentityButNotAnotherCashbookEntry() {
        when(store.paymentReplay(any())).thenReturn(MATCH);
        receive();
        verify(store).insertInbox(any());
        verify(store, never()).insertCashbook(any());
    }

    @Test
    void eventConflictStopsBeforeLookingUpPaymentOrWriting() {
        when(store.eventReplay(any())).thenReturn(CONFLICT);
        assertConflict();
        verify(store, never()).paymentReplay(any());
        verify(store, never()).insertInbox(any());
    }

    @Test
    void conflictingOrUnprovenOriginalPaymentStopsBeforeWriting() {
        when(store.paymentReplay(any())).thenReturn(CONFLICT);
        assertConflict();
        verify(store, never()).insertInbox(any());
    }

    @Test
    void orphanInboxIsRejectedWithoutRepair() {
        when(store.eventReplay(any())).thenReturn(MATCH);
        assertConflict();
        verify(store, never()).insertInbox(any());
    }

    @Test
    void invisibleInboxInsertCollisionIsNotAReplay() {
        when(store.insertInbox(any())).thenReturn(0);
        assertConflict();
    }

    @Test
    void invisibleAliasCollisionIsNotAcknowledgedEvenWhenPaymentMatches() {
        when(store.paymentReplay(any())).thenReturn(MATCH);
        when(store.insertInbox(any())).thenReturn(0);
        assertConflict();
    }

    @Test
    void cashbookAffectedRowGuardRejectsAnUnpostedReceipt() {
        when(store.insertCashbook(any())).thenReturn(0);
        assertThatThrownBy(this::receive)
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Order payment identity or payload conflicts");
        verify(store).insertInbox(any());
    }

    @Test
    void missingPaymentIdKeepsLegacyOrderIdentity() {
        receive(null, "CASH", BigDecimal.ONE);
        var argument = ArgumentCaptor.forClass(OrderPaymentStore.Posting.class);
        verify(store).prepare(argument.capture());
        assertThat(argument.getValue().sourceId()).isEqualTo(order);
    }

    @Test
    void acceptedMethodsKeepFundMappingAndMaximumIntegerMoney() {
        for (String method : List.of("CASH", "VIETQR", "CARD", "OTHER")) {
            receive(payment, method, new BigDecimal("99999999999999"));
        }
        var argument = ArgumentCaptor.forClass(OrderPaymentStore.Posting.class);
        verify(store, times(4)).prepare(argument.capture());
        assertThat(argument.getAllValues())
                .extracting(OrderPaymentStore.Posting::fund)
                .containsExactly("CASH", "BANK", "BANK", "BANK");
    }

    @Test
    void invalidAmountsAndMethodsNeverReachPersistence() {
        for (BigDecimal amount :
                List.of(
                        BigDecimal.ZERO,
                        new BigDecimal("-1"),
                        new BigDecimal("1.5"),
                        new BigDecimal("100000000000000"))) {
            assertThatThrownBy(() -> receive(payment, "CASH", amount))
                    .isInstanceOfSatisfying(
                            ResponseStatusException.class,
                            failure -> {
                                assertThat(failure.getStatusCode())
                                        .isEqualTo(HttpStatus.BAD_REQUEST);
                                assertThat(failure.getReason()).isEqualTo("Invalid order payment");
                            });
        }
        assertThatThrownBy(() -> receive(payment, "UNKNOWN", BigDecimal.ONE))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> receive(payment, null, BigDecimal.ONE))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> receive(payment, "CASH", null))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(store, jdbc);
    }

    @Test
    void invalidScopeIdentityOrPayloadNeverReachPersistence() {
        assertThatThrownBy(
                        () ->
                                service.recordOrderPayment(
                                        null,
                                        branch,
                                        shift,
                                        order,
                                        payment,
                                        event,
                                        "CASH",
                                        BigDecimal.ONE,
                                        "{}"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(
                        () ->
                                service.recordOrderPayment(
                                        tenant,
                                        branch,
                                        shift,
                                        order,
                                        payment,
                                        event,
                                        "CASH",
                                        BigDecimal.ONE,
                                        null))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(store, jdbc);
    }

    @Test
    void persistenceFailurePropagatesWithoutACompensatingOutcome() {
        var fault = new DataAccessResourceFailureException("owned test database fault");
        doThrow(fault).when(store).insertCashbook(any());
        assertThatThrownBy(this::receive).isSameAs(fault);
        verify(store).insertInbox(any());
    }
}
