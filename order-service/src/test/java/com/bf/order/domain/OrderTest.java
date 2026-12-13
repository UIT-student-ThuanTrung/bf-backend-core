package com.bf.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

class OrderTest {
    @Test
    void fullPaymentPreservesExistingDineInClaim() {
        var order = order();
        order.add(item());
        var amount = order.balanceDue();
        var payment = order.recordPayment(UUID.randomUUID(), "CASH", amount, null, actor, now);
        assertThat(payment.amount()).isEqualByComparingTo(amount);
        assertThat(order.status()).isEqualTo(Order.Status.PAID);
        assertThat(order.holdsTable()).as("v3.6: payment does not release the table").isTrue();
    }

    @Test
    void partialAndFinalPaymentsDoNotReacquireAnExplicitlyReleasedClaim() {
        var order = order();
        order.add(item());
        order.releaseTable();
        order.recordPayment(UUID.randomUUID(), "CASH", BigDecimal.ONE, null, actor, now);
        assertThat(order.holdsTable()).isFalse();
        order.recordPayment(UUID.randomUUID(), "CARD", order.balanceDue(), "card-ref", actor, now);
        assertThat(order.status()).isEqualTo(Order.Status.PAID);
        assertThat(order.holdsTable()).isFalse();
    }

    @Test
    void takeawayPaymentNeverAcquiresATableClaim() {
        var order = new Order(UUID.randomUUID(), tenant, branch,
                new Order.OpenShift(UUID.randomUUID(), tenant, branch, "OPEN"), null,
                actor, now, Order.Source.POS, Order.Type.TAKEAWAY);
        order.add(item());
        order.recordPayment(UUID.randomUUID(), "CASH", BigDecimal.ONE, null, actor, now);
        assertThat(order.holdsTable()).isFalse();
        order.recordPayment(UUID.randomUUID(), "CARD", order.balanceDue(), "card-ref", actor, now);
        assertThat(order.holdsTable()).isFalse();
        assertThat(order.tableId()).isNull();
    }

    @Test
    void settledServingOrderKeepsItsClaimUntilExplicitReleaseWithoutChangingMoney() {
        var order = order();
        var item = item();
        order.add(item);
        order.recordPayment(UUID.randomUUID(), "CASH", order.balanceDue(), null, actor, now);
        var snapshot = order.paidSnapshot();
        var payments = List.copyOf(order.payments());
        send(order, item);
        order.progress(item.orderItemId(), Order.Progress.IN_PROGRESS);
        order.progress(item.orderItemId(), Order.Progress.DONE);
        order.progress(item.orderItemId(), Order.Progress.SERVED);
        assertThat(order.completed()).isTrue();
        assertThat(order.holdsTable()).isTrue();
        order.releaseTable();
        order.releaseTable();
        assertThat(order.holdsTable()).isFalse();
        assertThat(order.paidSnapshot()).isSameAs(snapshot);
        assertThat(order.payments()).containsExactlyElementsOf(payments);
        assertThatThrownBy(() -> order.add(item())).hasMessage("FINANCIAL_DATA_LOCKED");
    }

    @Test
    void incompleteCaptureDoesNotInventBaseAndLegacyShapeIsPreserved() {
        var mapper = JsonMapper.builder().findAndAddModules().build();
        var variant = UUID.randomUUID();
        var capture = new RecipeReferenceSet.Capture(2, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), variant,
                List.of(), List.of(), Instant.now(), "INCOMPLETE", List.of(new RecipeReferenceSet.Problem(
                "MISSING_EFFECTIVE_FORMULA", RecipeReferenceSet.OwnerType.PRODUCT_VARIANT, variant)));
        var incomplete = new RecipeReferenceSet(List.of(), capture);
        incomplete.requireSelection(variant, List.of());
        assertThat(incomplete.verificationStatus()).isEqualTo("INCOMPLETE");
        assertThat(mapper.readValue(mapper.writeValueAsString(incomplete), RecipeReferenceSet.class)).isEqualTo(incomplete);
        var legacy = new RecipeReferenceSet(List.of(new RecipeReferenceSet.Reference(UUID.randomUUID(),
                RecipeReferenceSet.OwnerType.PRODUCT_VARIANT, variant, 1)));
        String historical = mapper.writeValueAsString(legacy);
        assertThat(mapper.readTree(historical).has("capture")).isFalse();
        assertThat(mapper.readValue(historical, RecipeReferenceSet.class).verificationStatus()).isEqualTo("LEGACY_UNVERIFIED");
        assertThat(mapper.writeValueAsString(mapper.readValue(historical, RecipeReferenceSet.class))).isEqualTo(historical);
    }

    @Test
    void incompleteCaptureRequiresExhaustiveTruthfulProblems() {
        var variant = UUID.randomUUID();
        var emptyComplete = new RecipeReferenceSet.Capture(2, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), variant,
                List.of(), List.of(), Instant.now(), "COMPLETE", List.of());
        assertThatThrownBy(() -> new RecipeReferenceSet(List.of(), emptyComplete)).hasMessage("INVALID_RECIPE_REFERENCE_CAPTURE");
        var missing = new RecipeReferenceSet.Capture(2, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), variant,
                List.of(), List.of(), Instant.now(), "INCOMPLETE", List.of(new RecipeReferenceSet.Problem(
                "MISSING_EFFECTIVE_FORMULA", RecipeReferenceSet.OwnerType.PRODUCT_VARIANT, variant)));
        assertThatThrownBy(() -> new RecipeReferenceSet(List.of(new RecipeReferenceSet.Reference(UUID.randomUUID(),
                RecipeReferenceSet.OwnerType.PRODUCT_VARIANT, variant, 1)), missing)).hasMessage("INVALID_RECIPE_REFERENCE_CAPTURE");
    }

    @Test
    void legacyQuoteJsonRetainsRouteAndRouteOnlyChangeIsNotSameSale() {
        var mapper = JsonMapper.builder().findAndAddModules().build();
        var original = quote("legacy-revision");
        String historical = mapper.writeValueAsString(original);
        var decoded = mapper.readValue(historical, Order.Quote.class);
        assertThat(decoded).isEqualTo(original);
        assertThat(mapper.readTree(historical).properties()).hasSize(11);
        var changed = new Order.Quote(original.variantId(), original.unitPriceSnapshot(), original.vatRate(),
                UUID.randomUUID(), original.revision(), original.verifiedAt(), original.options());
        assertThat(original.sameSale(changed)).isFalse();
        assertThat(decoded.prepAreaId()).isEqualTo(area);
    }

    static final UUID tenant = UUID.randomUUID(),
            branch = UUID.randomUUID(),
            actor = UUID.randomUUID(),
            variant = UUID.randomUUID(),
            area = UUID.randomUUID();
    static final Instant now = Instant.parse("2026-11-16T00:00:00Z");

    static Order order() {
        return new Order(
                UUID.randomUUID(),
                tenant,
                branch,
                new Order.OpenShift(UUID.randomUUID(), tenant, branch, "OPEN"),
                UUID.randomUUID(),
                actor,
                now,
                Order.Source.POS);
    }

    static Order.Quote quote(String revision) {
        return new Order.Quote(
                variant,
                new BigDecimal("108000"),
                new BigDecimal("8"),
                area,
                revision,
                now,
                List.of());
    }

    static Order.Item item() {
        return new Order.Item(
                UUID.randomUUID(), quote("v1"), 2, "ít đá", Order.Progress.DRAFT, actor, now);
    }

    static RecipeReferenceSet refs(UUID recipe, int version) {
        return new RecipeReferenceSet(
                List.of(
                        new RecipeReferenceSet.Reference(
                                recipe,
                                RecipeReferenceSet.OwnerType.PRODUCT_VARIANT,
                                variant,
                                version)));
    }

    static Order.Batch send(Order order, Order.Item item) {
        return order.send(
                UUID.randomUUID(),
                Set.of(item.orderItemId()),
                Map.of(item.orderItemId(), item.quote()),
                Map.of(item.orderItemId(), refs(UUID.randomUUID(), 1)),
                now);
    }

    @Test
    void draftHoldsTableAndDoesNotCreateKitchenOrConsumption() {
        var order = order();
        order.add(item());
        assertThat(order.status()).isEqualTo(Order.Status.DRAFT);
        assertThat(order.holdsTable()).isTrue();
        assertThat(order.batches()).isEmpty();
    }

    @Test
    void requiresOpenShiftInExactScope() {
        for (var shift :
                List.of(
                        new Order.OpenShift(UUID.randomUUID(), tenant, branch, "CLOSED"),
                        new Order.OpenShift(UUID.randomUUID(), UUID.randomUUID(), branch, "OPEN"),
                        new Order.OpenShift(UUID.randomUUID(), tenant, UUID.randomUUID(), "OPEN"))) {
            assertThatThrownBy(
                            () ->
                                    new Order(
                                            UUID.randomUUID(),
                                            tenant,
                                            branch,
                                            shift,
                                            UUID.randomUUID(),
                                            actor,
                                            now,
                                            Order.Source.POS))
                    .isInstanceOf(OrderFailure.class);
        }
    }

    @Test
    void sendsAllUnsentQuantityAndGroupsTicketsByPrepArea() {
        var order = order();
        var a = item();
        var b = item();
        order.add(a);
        order.add(b);
        var batch =
                order.send(
                        UUID.randomUUID(),
                        Set.of(a.orderItemId(), b.orderItemId()),
                        Map.of(a.orderItemId(), a.quote(), b.orderItemId(), b.quote()),
                        Map.of(
                                a.orderItemId(),
                                refs(UUID.randomUUID(), 1),
                                b.orderItemId(),
                                refs(UUID.randomUUID(), 1)),
                        now);
        assertThat(batch.parts()).extracting(Order.Part::quantity).containsExactly(2, 2);
        assertThat(batch.parts())
                .extracting(Order.Part::ticketId)
                .containsOnly(batch.parts().getFirst().ticketId());
        assertThat(order.status()).isEqualTo(Order.Status.PENDING);
        assertThat(order.items()).allMatch(i -> i.status() == Order.Progress.QUEUED);
    }

    @Test
    void multipleBatchesKeepOriginalRecipeAndPriceSnapshots() {
        var order = order();
        var a = item();
        order.add(a);
        var first = send(order, a);
        var b = item();
        order.add(b);
        var second =
                order.send(
                        UUID.randomUUID(),
                        Set.of(b.orderItemId()),
                        Map.of(b.orderItemId(), b.quote()),
                        Map.of(b.orderItemId(), refs(UUID.randomUUID(), 2)),
                        now.plusSeconds(10));
        assertThat(order.batches().getFirst()).isEqualTo(first);
        assertThat(first.parts().getFirst().references().recipes().getFirst().version())
                .isEqualTo(1);
        assertThat(second.parts().getFirst().references().recipes().getFirst().version())
                .isEqualTo(2);
        assertThat(first.financialSnapshot().gross()).isEqualByComparingTo("216000");
        assertThat(second.financialSnapshot().gross()).isEqualByComparingTo("216000");
        assertThat(order.totals().gross()).isEqualByComparingTo("432000");
        assertThatThrownBy(() -> send(order, a)).isInstanceOf(OrderFailure.class);
    }

    @Test
    void priceChangeRequiresExplicitDraftConfirmationAndFailureIsAtomic() {
        var order = order();
        var a = item();
        order.add(a);
        assertThatThrownBy(
                        () ->
                                order.send(
                                        UUID.randomUUID(),
                                        Set.of(a.orderItemId()),
                                        Map.of(a.orderItemId(), quote("v2")),
                                        Map.of(a.orderItemId(), refs(UUID.randomUUID(), 1)),
                                        now))
                .isInstanceOf(OrderFailure.class)
                .hasMessage("PRICE_CONFIRMATION_REQUIRED");
        assertThat(order.batches()).isEmpty();
        assertThat(order.items().getFirst().status()).isEqualTo(Order.Progress.DRAFT);
        order.replace(
                new Order.Item(
                        a.orderItemId(),
                        quote("v2"),
                        2,
                        a.note(),
                        Order.Progress.DRAFT,
                        actor,
                        now));
        send(order, order.items().getFirst());
        assertThat(order.batches()).hasSize(1);
    }

    @Test
    void sentItemCannotBeEditedRemovedOrSentAgain() {
        var order = order();
        var a = item();
        order.add(a);
        send(order, a);
        assertThatThrownBy(() -> order.replace(a)).isInstanceOf(OrderFailure.class);
        assertThatThrownBy(() -> order.remove(a.orderItemId())).isInstanceOf(OrderFailure.class);
        assertThatThrownBy(() -> send(order, a)).isInstanceOf(OrderFailure.class);
    }

    @Test
    void paidLocksFinancialsAndKeepsKitchenAndTableLive() {
        var order = order();
        var a = item();
        order.add(a);
        order.markPaid(new BigDecimal("216000"));
        var snapshot = order.paidSnapshot();
        assertThatThrownBy(() -> order.add(item())).hasMessage("FINANCIAL_DATA_LOCKED");
        assertThatThrownBy(() -> order.remove(a.orderItemId())).hasMessage("FINANCIAL_DATA_LOCKED");
        send(order, a);
        order.progress(a.orderItemId(), Order.Progress.IN_PROGRESS);
        order.progress(a.orderItemId(), Order.Progress.DONE);
        order.progress(a.orderItemId(), Order.Progress.SERVED);
        assertThat(order.status()).isEqualTo(Order.Status.PAID);
        assertThat(order.holdsTable()).isTrue();
        assertThat(order.paidSnapshot()).isSameAs(snapshot);
        assertThat(order.totals()).isEqualTo(snapshot);
    }

    @Test
    void invalidProgressPaymentAndDiscardAreRejected() {
        var order = order();
        var a = item();
        order.add(a);
        assertThatThrownBy(() -> order.progress(a.orderItemId(), Order.Progress.DONE))
                .isInstanceOf(OrderFailure.class);
        assertThatThrownBy(() -> order.markPaid(BigDecimal.ONE)).isInstanceOf(OrderFailure.class);
        send(order, a);
        assertThatThrownBy(order::discardDraft).isInstanceOf(OrderFailure.class);
    }

    @Test
    void controlledDraftDiscardReleasesClaim() {
        var order = order();
        order.add(item());
        order.discardDraft();
        assertThat(order.holdsTable()).isFalse();
        assertThat(order.status()).isEqualTo(Order.Status.CANCELLED);
        assertThatThrownBy(() -> order.add(item())).isInstanceOf(OrderFailure.class);
    }

    @Test
    void missingWrongOrDuplicateRecipeReferencesFailBeforeMutation() {
        var order = order();
        var a = item();
        order.add(a);
        assertThatThrownBy(
                        () ->
                                order.send(
                                        UUID.randomUUID(),
                                        Set.of(a.orderItemId()),
                                        Map.of(a.orderItemId(), a.quote()),
                                        Map.of(),
                                        now))
                .hasMessage("RECIPE_REFERENCE_REQUIRED");
        var wrong =
                new RecipeReferenceSet(
                        List.of(
                                new RecipeReferenceSet.Reference(
                                        UUID.randomUUID(),
                                        RecipeReferenceSet.OwnerType.PRODUCT_VARIANT,
                                        UUID.randomUUID(),
                                        1)));
        assertThatThrownBy(
                        () ->
                                order.send(
                                        UUID.randomUUID(),
                                        Set.of(a.orderItemId()),
                                        Map.of(a.orderItemId(), a.quote()),
                                        Map.of(a.orderItemId(), wrong),
                                        now))
                .hasMessage("RECIPE_REFERENCE_MISMATCH");
        assertThat(order.batches()).isEmpty();
        assertThat(order.status()).isEqualTo(Order.Status.DRAFT);
    }

    @Test
    void enforcesQuantityNoteMoneyAndReferenceImmutability() {
        assertThatThrownBy(
                        () ->
                                new Order.Item(
                                        UUID.randomUUID(),
                                        quote("1"),
                                        0,
                                        null,
                                        Order.Progress.DRAFT,
                                        actor,
                                        now))
                .isInstanceOf(OrderFailure.class);
        assertThatThrownBy(
                        () ->
                                new Order.Item(
                                        UUID.randomUUID(),
                                        quote("1"),
                                        1,
                                        "x".repeat(201),
                                        Order.Progress.DRAFT,
                                        actor,
                                        now))
                .isInstanceOf(OrderFailure.class);
        var reference = refs(UUID.randomUUID(), 1);
        assertThatThrownBy(() -> reference.recipes().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void firstCompletedPaymentLocksEveryFinancialEditAndDiscardButKeepsProgressLive() {
        var order = order();
        var a = item();
        order.add(a);
        order.recordPayment(UUID.randomUUID(), "CASH", BigDecimal.ONE, null, actor, now);
        assertThat(order.hasCompletedPayment()).isTrue();
        for (Runnable edit :
                List.<Runnable>of(
                        () -> order.add(item()),
                        () -> order.replace(a),
                        () -> order.remove(a.orderItemId()),
                        () -> order.cancelItem(a.orderItemId(), "test", actor, true),
                        order::discardDraft,
                        () -> order.applyDiscounts(null, List.of(), actor, now),
                        () ->
                                order.applyServiceFee(
                                        ServiceFeeCalculator.Mode.DISABLED, "v1", null, null, now))) {
            assertThatThrownBy(edit::run).hasMessage("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        }
        send(order, a);
        order.progress(a.orderItemId(), Order.Progress.IN_PROGRESS);
        order.progress(a.orderItemId(), Order.Progress.DONE);
        order.progress(a.orderItemId(), Order.Progress.SERVED);
        order.recordPayment(UUID.randomUUID(), "CARD", order.balanceDue(), "external", actor, now);
        assertThat(order.status()).isEqualTo(Order.Status.PAID);
    }

    @Test
    void invalidPaymentMethodOrFractionalVndCannotCreateACompletedPayment() {
        var order = order();
        order.add(item());
        assertThatThrownBy(
                        () ->
                                order.recordPayment(
                                        UUID.randomUUID(),
                                        "UNKNOWN",
                                        BigDecimal.ONE,
                                        null,
                                        actor,
                                        now))
                .hasMessage("INVALID_PAYMENT_METHOD");
        assertThatThrownBy(
                        () ->
                                order.recordPayment(
                                        UUID.randomUUID(),
                                        "CASH",
                                        new BigDecimal("1.5"),
                                        null,
                                        actor,
                                        now))
                .hasMessage("INVALID_MONEY");
        assertThat(order.payments()).isEmpty();
    }
}
