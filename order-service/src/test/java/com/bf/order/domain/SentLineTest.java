package com.bf.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

class SentLineTest {
    private final Order order = OrderTest.order();
    private final Order.Item first = OrderTest.item();
    private final UUID line = first.orderItemId();
    private final UUID actor = first.createdBy();
    private final UUID part;
    private final SentItemChange.Reason reason = SentItemChange.Reason.INPUT_ERROR;

    SentLineTest() {
        order.add(first);
        part = OrderTest.send(order, first).parts().getFirst().partId();
    }

    private SentItemChange.Decision change(SentItemChange.State state, SentItemChange.Operation operation) {
        return SentItemChange.assess(
                Set.of(part), List.of(new SentItemChange.Fact(part, state)), operation, reason, List.of());
    }

    @Test
    void queuedNotePreservesCommittedIdentityAndPrice() {
        var edit = change(SentItemChange.State.QUEUED, SentItemChange.Operation.NOTE);
        order.applySentChange(line, edit, reason, "new", null, actor, null);
        var item = order.items().getFirst();
        assertThat(item.orderItemId()).isEqualTo(line);
        assertThat(item.note()).isEqualTo("new");
        assertThat(item.quote()).isEqualTo(first.quote());
        assertThat(order.batches()).hasSize(1);
        assertThat(order.holdsTable()).isTrue();
    }

    @Test
    void cookedReplacementRequiresDifferentReviewerAndKeepsHistory() {
        var edit = change(SentItemChange.State.DONE, SentItemChange.Operation.NOTE);
        var replacement = OrderTest.item();
        assertThatThrownBy(() -> order.applySentChange(line, edit, reason, null, replacement, actor, actor))
                .hasMessage("INDEPENDENT_APPROVER_REQUIRED");
        assertThat(order.items()).hasSize(1);
        order.applySentChange(line, edit, reason, null, replacement, actor, UUID.randomUUID());
        assertThat(order.items()).contains(replacement);
        assertThat(order.items().stream().filter(i -> i.orderItemId().equals(line)).findFirst().orElseThrow().status())
                .isEqualTo(Order.Progress.CANCELLED);
        assertThat(order.batches().getFirst().parts().getFirst().partId()).isEqualTo(part);
        assertThat(order.holdsTable()).isTrue();
        assertThat(order.finalPayable()).isEqualByComparingTo(replacement.quote().gross(replacement.quantity()));
    }

    @Test
    void lastCancellationReleasesTableButNotWhileThereIsAnotherLine() {
        var edit = change(SentItemChange.State.QUEUED, SentItemChange.Operation.CANCEL);
        order.applySentChange(line, edit, reason, null, null, actor, null);
        assertThat(order.status()).isEqualTo(Order.Status.CANCELLED);
        assertThat(order.holdsTable()).isFalse();
        var other = OrderTest.order();
        other.add(first);
        OrderTest.send(other, first);
        other.add(OrderTest.item());
        other.applySentChange(line, edit, reason, null, null, actor, null);
        assertThat(other.holdsTable()).isTrue();
    }
}
