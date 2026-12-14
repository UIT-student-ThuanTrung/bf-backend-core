package com.bf.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.order.domain.SentItemChange.Actual;
import com.bf.order.domain.SentItemChange.Fact;
import com.bf.order.domain.SentItemChange.Operation;
import com.bf.order.domain.SentItemChange.Reason;
import com.bf.order.domain.SentItemChange.State;
import com.bf.order.domain.SentItemChange.Usage;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;

class SentItemChangeTest {
    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();
    private final Reason reason = Reason.INPUT_ERROR;

    @Test
    void notesRemainDirectOnlyBeforePreparation() {
        var result =
                SentItemChange.assess(
                        Set.of(a), List.of(new Fact(a, State.QUEUED)), Operation.NOTE, reason, List.of());
        assertThat(result.independentPin()).isFalse();
        assertThat(result.operation()).isEqualTo(Operation.NOTE);
        assertThat(result.referenceOnly()).isEmpty();
        assertThat(result.actuals()).isEmpty();
    }

    @Test
    void partialCompletionNeverChargesAnAlreadyConsumedPart() {
        var c = UUID.randomUUID();
        var used = new Actual(a, List.of(new Usage(UUID.randomUUID(), new BigDecimal("0.125"))));
        var states =
                List.of(
                        new Fact(a, State.IN_PROGRESS),
                        new Fact(b, State.DONE),
                        new Fact(c, State.SENT_WITHOUT_KDS));
        var result =
                SentItemChange.assess(Set.of(a, b, c), states, Operation.NOTE, reason, List.of(used));
        assertThat(result.independentPin()).isTrue();
        assertThat(result.operation()).isEqualTo(Operation.REPLACE);
        assertThat(result.referenceOnly()).containsExactlyInAnyOrder(b, c);
        assertThat(result.actuals()).containsExactly(used);
        for (var wrong : List.of(List.<Actual>of(), List.of(used, used), List.of(new Actual(b, List.of())))) {
            assertThatThrownBy(
                            () -> SentItemChange.assess(Set.of(a, b, c), states, Operation.CANCEL, reason, wrong))
                    .isInstanceOf(OrderFailure.class);
        }
    }

    @Test
    void rejectsIncompleteDuplicateForeignOrFinalStateForWholeLine() {
        var ok = new Fact(a, State.QUEUED);
        for (var states :
                List.of(
                        List.of(ok),
                        List.of(ok, ok),
                        List.of(ok, new Fact(UUID.randomUUID(), State.IN_PROGRESS)),
                        List.of(ok, new Fact(b, null)),
                        List.of(ok, new Fact(b, State.SERVED)),
                        List.of(ok, new Fact(b, State.CANCELLED)))) {
            assertThatThrownBy(
                            () -> SentItemChange.assess(Set.of(a, b), states, Operation.CANCEL, reason, List.of()))
                    .isInstanceOf(OrderFailure.class);
        }
    }

    @Test
    void requiresExplicitReportedUsageAndRejectsDuplicateOrInvalidQuantities() {
        var positive = new Usage(b, BigDecimal.ONE);
        assertThatThrownBy(() -> new Actual(a, null)).isInstanceOf(OrderFailure.class);
        assertThatThrownBy(() -> new Actual(a, List.of(positive, positive))).isInstanceOf(OrderFailure.class);
        for (String value : List.of("-1", "0", "0.0001", "1000000000")) {
            assertThatThrownBy(() -> new Actual(a, List.of(new Usage(b, new BigDecimal(value)))))
                    .isInstanceOf(OrderFailure.class);
        }
        var empty = new Actual(a, List.of());
        var result =
                SentItemChange.assess(
                        Set.of(a),
                        List.of(new Fact(a, State.IN_PROGRESS)),
                        Operation.CANCEL,
                        reason,
                        List.of(empty));
        assertThat(result.independentPin()).isTrue();
        assertThat(result.operation()).isEqualTo(Operation.CANCEL);
    }
}
