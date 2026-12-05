package com.bf.cashflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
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
    private CashShiftStore shifts;
    private OrderPaymentStore store;
    private CashShiftService service;

    @BeforeEach
    void setup() {
        shifts = mock(CashShiftStore.class);
        store = mock(OrderPaymentStore.class);
        service = new CashShiftService(shifts, store);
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
        verifyNoInteractions(shifts);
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
        verifyNoInteractions(store, shifts);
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
        verifyNoInteractions(store, shifts);
    }

    @Test
    void persistenceFailurePropagatesWithoutACompensatingOutcome() {
        var fault = new DataAccessResourceFailureException("owned test database fault");
        doThrow(fault).when(store).insertCashbook(any());
        assertThatThrownBy(this::receive).isSameAs(fault);
        verify(store).insertInbox(any());
    }

    private CashShiftStore.ShiftRow shiftRow(
            UUID id, String status, BigDecimal initial, BigDecimal actual) {
        return new CashShiftStore.ShiftRow(
                id,
                tenant,
                branch,
                status,
                event,
                Instant.parse("2026-12-01T01:00:00Z"),
                "OPEN".equals(status) ? null : payment,
                "OPEN".equals(status) ? null : Instant.parse("2026-12-01T02:00:00Z"),
                initial,
                actual);
    }

    @Test
    void shiftOpenKeepsDecisionOrderDefaultAndGeneratedIdentityIgnoringExistingCount() {
        when(shifts.findCurrentOpen(tenant, branch)).thenReturn(Optional.empty());
        when(shifts.findById(eq(tenant), eq(branch), any()))
                .thenAnswer(
                        invocation ->
                                Optional.of(
                                        shiftRow(
                                                invocation.getArgument(2),
                                                "OPEN",
                                                BigDecimal.ZERO,
                                                null)));
        // Characterization: the old service did not inspect INSERT's affected-row count.
        when(shifts.insertOpen(any(), eq(tenant), eq(branch), eq(event), eq(BigDecimal.ZERO)))
                .thenReturn(0);
        var result = service.openShift(tenant, branch, event, null);
        assertThat(result.shiftId()).isNotNull();
        assertThat(result.status()).isEqualTo("OPEN");
        assertThat(result.initialBalance()).isEqualByComparingTo("0");
        assertThat(mockingDetails(shifts).getInvocations())
                .extracting(i -> i.getMethod().getName())
                .containsExactly(
                        "prepareScope",
                        "prepareScope",
                        "findCurrentOpen",
                        "insertOpen",
                        "prepareScope",
                        "findById");
        verify(shifts, times(3)).prepareScope(tenant, branch);
        verify(shifts).findCurrentOpen(tenant, branch);
        verify(shifts).insertOpen(result.shiftId(), tenant, branch, event, BigDecimal.ZERO);
        verify(shifts).findById(tenant, branch, result.shiftId());
        verifyNoMoreInteractions(shifts);
        verifyNoInteractions(store);
    }

    @Test
    void shiftOpenKeepsExplicitBalanceAndDuplicateDecisionBeforeInsert() {
        when(shifts.findCurrentOpen(tenant, branch))
                .thenReturn(Optional.of(shiftRow(shift, "OPEN", BigDecimal.TEN, null)));
        assertThatThrownBy(() -> service.openShift(tenant, branch, event, BigDecimal.TEN))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409 CONFLICT")
                .hasMessageContaining("An open shift already exists for this branch");
        verify(shifts, never()).insertOpen(any(), any(), any(), any(), any());
        verify(shifts, times(2)).prepareScope(tenant, branch);
        verifyNoInteractions(store);
    }

    @Test
    void shiftOpenPassesExplicitBalanceWithoutChangingAmountPolicy() {
        when(shifts.findCurrentOpen(tenant, branch)).thenReturn(Optional.empty());
        when(shifts.findById(eq(tenant), eq(branch), any()))
                .thenAnswer(
                        invocation ->
                                Optional.of(
                                        shiftRow(
                                                invocation.getArgument(2),
                                                "OPEN",
                                                BigDecimal.TEN,
                                                null)));
        var result = service.openShift(tenant, branch, event, BigDecimal.TEN);
        verify(shifts).insertOpen(result.shiftId(), tenant, branch, event, BigDecimal.TEN);
        assertThat(result.initialBalance()).isEqualTo(BigDecimal.TEN);
    }

    @Test
    void shiftCloseRequiresOneTransitionAndKeepsReadDecisionWriteReread() {
        var open = shiftRow(shift, "OPEN", BigDecimal.TEN, null);
        var closed = shiftRow(shift, "CLOSED", BigDecimal.TEN, BigDecimal.ONE);
        when(shifts.findById(tenant, branch, shift))
                .thenReturn(Optional.of(open), Optional.of(closed));
        when(shifts.close(tenant, branch, shift, payment, BigDecimal.ONE)).thenReturn(1);
        var result = service.closeShift(tenant, branch, shift, payment, BigDecimal.ONE);
        assertThat(result.status()).isEqualTo("CLOSED");
        assertThat(result.closedBy()).isEqualTo(payment);
        assertThat(result.actualCashBalance()).isEqualTo(BigDecimal.ONE);
        assertThat(mockingDetails(shifts).getInvocations())
                .extracting(i -> i.getMethod().getName())
                .containsExactly(
                        "prepareScope",
                        "prepareScope",
                        "findById",
                        "close",
                        "prepareScope",
                        "findById");
        verify(shifts, times(3)).prepareScope(tenant, branch);
        verify(shifts, times(2)).findById(tenant, branch, shift);
        verify(shifts).close(tenant, branch, shift, payment, BigDecimal.ONE);
        verifyNoMoreInteractions(shifts);
        verifyNoInteractions(store);
    }

    @Test
    void shiftMissingRemainsApplication404AndCloseNeverWrites() {
        when(shifts.findById(tenant, branch, shift)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.closeShift(tenant, branch, shift, event, BigDecimal.TEN))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404 NOT_FOUND")
                .hasMessageContaining("Shift not found");
        verify(shifts, never()).close(any(), any(), any(), any(), any());
    }

    @Test
    void shiftClosedRemainsApplication409AndNeverWritesAgain() {
        when(shifts.findById(tenant, branch, shift))
                .thenReturn(
                        Optional.of(shiftRow(shift, "CLOSED", BigDecimal.ZERO, BigDecimal.ONE)));
        assertThatThrownBy(() -> service.closeShift(tenant, branch, shift, event, BigDecimal.TEN))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409 CONFLICT")
                .hasMessageContaining("Shift is not OPEN");
        verify(shifts, never()).close(any(), any(), any(), any(), any());
    }

    @Test
    void shiftCurrentEmptyAndClosedVerifyPreserveReadMapping() {
        when(shifts.findCurrentOpen(tenant, branch)).thenReturn(Optional.empty());
        assertThat(service.findCurrentOpenShift(tenant, branch)).isEmpty();
        var row = shiftRow(shift, "CLOSED", BigDecimal.TEN, BigDecimal.ONE);
        when(shifts.findById(tenant, branch, shift)).thenReturn(Optional.of(row));
        var result = service.verifyShift(tenant, branch, shift);
        assertThat(result)
                .isEqualTo(
                        new CashShiftService.ShiftView(
                                row.shiftId(),
                                row.tenantId(),
                                row.branchId(),
                                row.status(),
                                row.openedBy(),
                                row.openedAt(),
                                row.closedBy(),
                                row.closedAt(),
                                row.initialBalance(),
                                row.actualCashBalance()));
        verify(shifts, times(2)).prepareScope(tenant, branch);
    }

    @Test
    void shiftStorageFailurePropagatesWithoutNewExceptionTranslation() {
        var failure = new DataAccessResourceFailureException("owned storage failure");
        when(shifts.findCurrentOpen(tenant, branch)).thenThrow(failure);
        assertThatThrownBy(() -> service.openShift(tenant, branch, event, BigDecimal.ZERO))
                .isSameAs(failure);
        verify(shifts, never()).insertOpen(any(), any(), any(), any(), any());
    }

    @Test
    void shiftUnsafeRuntimeRefusalStopsBeforeReads() {
        doThrow(new IllegalStateException("Cashflow runtime cannot bypass RLS"))
                .when(shifts)
                .prepareScope(tenant, branch);
        assertThatThrownBy(() -> service.getShift(tenant, branch, shift))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Cashflow runtime cannot bypass RLS");
        verify(shifts, never()).findById(any(), any(), any());
        verifyNoInteractions(store);
    }

    @Test
    void shiftCloseLostTransitionReturnsExistingConflictWithoutSuccessReread() {
        when(shifts.findById(tenant, branch, shift))
                .thenReturn(Optional.of(shiftRow(shift, "OPEN", BigDecimal.TEN, null)));
        when(shifts.close(tenant, branch, shift, payment, BigDecimal.ONE)).thenReturn(0);
        assertThatThrownBy(() -> service.closeShift(tenant, branch, shift, payment, BigDecimal.ONE))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409 CONFLICT")
                .hasMessageContaining("Shift is not OPEN");
        assertThat(mockingDetails(shifts).getInvocations())
                .extracting(i -> i.getMethod().getName())
                .containsExactly("prepareScope", "prepareScope", "findById", "close");
        verify(shifts, times(2)).prepareScope(tenant, branch);
        verify(shifts).findById(tenant, branch, shift);
        verify(shifts).close(tenant, branch, shift, payment, BigDecimal.ONE);
        verifyNoMoreInteractions(shifts);
        verifyNoInteractions(store);
    }

    @Test
    void shiftCloseImpossibleMultirowCountFailsClosedUsingSameConflict() {
        // shift_id PRIMARY KEY makes >1 impossible in PostgreSQL; guard remains defensive.
        when(shifts.findById(tenant, branch, shift))
                .thenReturn(Optional.of(shiftRow(shift, "OPEN", BigDecimal.ZERO, null)));
        when(shifts.close(tenant, branch, shift, payment, BigDecimal.ONE)).thenReturn(2);
        assertThatThrownBy(() -> service.closeShift(tenant, branch, shift, payment, BigDecimal.ONE))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409 CONFLICT")
                .hasMessageContaining("Shift is not OPEN");
        verify(shifts, times(1)).findById(tenant, branch, shift);
        verifyNoInteractions(store);
    }
}
