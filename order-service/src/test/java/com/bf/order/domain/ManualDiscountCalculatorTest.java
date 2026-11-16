package com.bf.order.domain;

import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.bf.order.domain.ManualDiscountCalculator.*;
import static com.bf.order.domain.PricingCalculationFailure.Code.*;

class ManualDiscountCalculatorTest {
    static BigDecimal n(String value) { return new BigDecimal(value); }
    static UUID id(long value) { return new UUID(0, value); }
    static LineInput line(long id, String price) {
        return new LineInput(id(id), 1, n(price), true, List.of(), true);
    }
    static AdjustmentInput percent(String value) { return new AdjustmentInput(AdjustmentType.PERCENT, n(value), "manual reason"); }
    static AdjustmentInput amount(String value) { return new AdjustmentInput(AdjustmentType.AMOUNT, n(value), "manual reason"); }
    static DiscountBreakdown run(List<LineInput> lines, List<LineAdjustment> adjustments, AdjustmentInput order) {
        return calculate(new CalculationInput(lines, adjustments, order == null ? null : new OrderAdjustment(order)));
    }
    static void failure(PricingCalculationFailure.Code code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(PricingCalculationFailure.class,
                ex -> assertThat(ex.code()).isEqualTo(code));
    }

    @Test void lineThenOrderIncludesEligibleSizeAndOptionsAcrossQuantity() {
        var input = new LineInput(id(1), 2, n("100"), true,
                List.of(new OptionInput(id(10), n("20"), true), new OptionInput(id(11), n("30"), false)), true);
        var result = run(List.of(input), List.of(new LineAdjustment(id(1), percent("25"))), percent("50"));
        var line = result.lines().getFirst();
        assertThat(line.originalGross()).isEqualByComparingTo("300");
        assertThat(line.eligibleGross()).isEqualByComparingTo("240");
        assertThat(line.lineAdjustment().applied()).isEqualByComparingTo("60");
        assertThat(result.orderDiscountEvaluation().basis()).isEqualByComparingTo("180");
        assertThat(line.allocatedOrderDiscount()).isEqualByComparingTo("90");
        assertThat(line.remainingGross()).isEqualByComparingTo("150");
        assertThat(result.discountTotal()).isEqualByComparingTo("150");
        assertThat(result.roundingRule()).isEqualTo(RULE);
    }

    @Test void eligibilityIsExplicitForSizeOptionsAndOrderScope() {
        var a = new LineInput(id(1), 1, n("100"), false,
                List.of(new OptionInput(id(11), n("20"), true)), true);
        var b = new LineInput(id(2), 1, n("100"), true, List.of(), false);
        var result = run(List.of(a, b), List.of(new LineAdjustment(id(2), percent("50"))), percent("100"));
        assertThat(result.orderDiscountEvaluation().basis()).isEqualByComparingTo("20");
        assertThat(result.lines().getFirst().remainingGross()).isEqualByComparingTo("100");
        assertThat(result.lines().get(1).allocatedOrderDiscount()).isZero();
        assertThat(result.lines().get(1).remainingGross()).isEqualByComparingTo("50");
    }

    @Test void roundsOrderOnceAndUsesCanonicalUuidTieBreakIncludingSignBit() {
        var a = new LineInput(UUID.fromString("7fffffff-0000-0000-0000-000000000001"), 1, n("5"), true, List.of(), true);
        var b = new LineInput(UUID.fromString("80000000-0000-0000-0000-000000000001"), 1, n("5"), true, List.of(), true);
        var result = run(List.of(b, a), List.of(), percent("10"));
        assertThat(result.discountTotal()).isEqualByComparingTo("1");
        assertThat(result.lines().getFirst().orderItemId()).isEqualTo(a.orderItemId());
        assertThat(result.lines().getFirst().allocatedOrderDiscount()).isEqualByComparingTo("1");
        assertThat(result.lines().get(1).allocatedOrderDiscount()).isZero();
        assertThat(run(List.of(a, b), List.of(), percent("10"))).isEqualTo(result);
    }

    @Test void largestRemainderPrefersActualRemainderBeforeId() {
        var result = run(List.of(line(1, "1"), line(2, "2"), line(3, "3")), List.of(), amount("2"));
        assertThat(result.lines().stream().map(LineResult::allocatedOrderDiscount)).containsExactly(n("0"), n("1"), n("1"));
    }

    @Test void amountAndPercentUseHalfUpAtTargetLevel() {
        var a = run(List.of(line(1, "10")), List.of(new LineAdjustment(id(1), amount("1.50"))), percent("6.25"));
        assertThat(a.lineDiscountTotal()).isEqualByComparingTo("2");
        assertThat(a.orderDiscountEvaluation().amountBeforeClamp()).isEqualByComparingTo("1"); // 8 * 6.25% = .5
        assertThat(run(List.of(line(1, "10")), List.of(), amount("1.49")).discountTotal()).isEqualByComparingTo("1");
    }

    @Test void clampRetainsOriginalRequestAndPreClampAmountEvenBeyondMoneyBounds() {
        var request = percent("9999999999.99");
        var result = run(List.of(line(1, "999999999999")), List.of(), request);
        var evaluation = result.orderDiscountEvaluation();
        assertThat(evaluation.request()).isEqualTo(request);
        assertThat(evaluation.amountBeforeClamp()).isGreaterThan(n("99999999999999"));
        assertThat(evaluation.clamped()).isTrue();
        assertThat(result.merchandiseGrossAfterDiscount()).isZero();
        var amountResult = run(List.of(line(1, "1")), List.of(), amount("99999999999999.99"));
        assertThat(amountResult.orderDiscountEvaluation().amountBeforeClamp()).isEqualByComparingTo("100000000000000");
        assertThat(amountResult.discountTotal()).isEqualByComparingTo("1");
    }

    @Test void zeroBasisStillMarksOverHundredPercentAndDoesNotMoveDiscountToIneligibleLines() {
        var excluded = new LineInput(id(1), 1, n("10"), true, List.of(), false);
        var result = run(List.of(excluded), List.of(), percent("101"));
        assertThat(result.orderDiscountEvaluation().clamped()).isTrue();
        assertThat(result.discountTotal()).isZero();
        assertThat(result.merchandiseGrossAfterDiscount()).isEqualByComparingTo("10");
        var zero = run(List.of(line(1, "0")), List.of(new LineAdjustment(id(1), percent("101"))), amount("1"));
        assertThat(zero.lines().getFirst().lineAdjustment().clamped()).isTrue();
        assertThat(zero.orderDiscountEvaluation().clamped()).isTrue();
        assertThat(zero.discountTotal()).isZero();
    }

    @Test void absentZeroAndHundredPercentAreDistinct() {
        var absent = run(List.of(line(1, "10")), List.of(), null);
        var zero = run(List.of(line(1, "10")), List.of(), percent("0"));
        var all = run(List.of(line(1, "10")), List.of(), percent("100"));
        assertThat(absent.orderDiscountEvaluation()).isNull();
        assertThat(absent.lines().getFirst().lineAdjustment()).isNull();
        assertThat(zero.orderDiscountEvaluation()).isNotNull();
        assertThat(zero.discountTotal()).isZero();
        assertThat(all.discountTotal()).isEqualByComparingTo("10");
        assertThat(all.orderDiscountEvaluation().clamped()).isFalse();
        assertThat(run(List.of(), List.of(), null).merchandiseGrossBeforeDiscount()).isZero();
    }

    @Test void signedOptionsMustLeaveRepresentableGrossAndEligibleBasis() {
        var valid = new LineInput(id(1), 1, n("100"), true, List.of(new OptionInput(id(9), n("-20"), true)), true);
        assertThat(run(List.of(valid), List.of(), percent("50")).discountTotal()).isEqualByComparingTo("40");
        for (var invalid : List.of(
                new LineInput(id(1), 1, n("100"), true, List.of(new OptionInput(id(9), n("-20"), false)), true),
                new LineInput(id(1), 1, n("100"), false, List.of(new OptionInput(id(9), n("-20"), true)), true),
                new LineInput(id(1), 1, n("10"), true, List.of(new OptionInput(id(9), n("-20"), true)), true))) {
            failure(INVALID_ELIGIBLE_BASIS, () -> run(List.of(invalid), List.of(), null));
        }
    }

    @Test void rejectsDuplicateLinesOptionsAdjustmentsAndUnknownTargets() {
        var a = line(1, "1");
        failure(DUPLICATE_ID, () -> run(List.of(a, a), List.of(), null));
        var adjustment = new LineAdjustment(id(1), amount("1"));
        failure(DUPLICATE_ID, () -> run(List.of(a), List.of(adjustment, adjustment), null));
        failure(UNKNOWN_ADJUSTMENT_TARGET, () -> run(List.of(a), List.of(new LineAdjustment(id(2), amount("1"))), null));
        var option = new OptionInput(id(9), n("1"), true);
        failure(DUPLICATE_ID, () -> new LineInput(id(1), 1, n("1"), true, List.of(option, option), true));
    }

    @Test void validatesPrecisionSignsMissingFieldsAndReasons() {
        failure(INVALID_INPUT, () -> percent("-1"));
        failure(INVALID_PRECISION, () -> percent("10000000000"));
        failure(INVALID_PRECISION, () -> amount("100000000000000"));
        failure(INVALID_PRECISION, () -> amount(".001"));
        failure(INVALID_PRECISION, () -> percent("1.001"));
        failure(INVALID_PRECISION, () -> line(1, "1.5"));
        failure(INVALID_PRECISION, () -> line(1, "1000000000000"));
        failure(INVALID_INPUT, () -> line(1, "-1"));
        failure(INVALID_INPUT, () -> new LineInput(id(1), 0, n("1"), true, List.of(), true));
        failure(INVALID_INPUT, () -> new AdjustmentInput(AdjustmentType.AMOUNT, n("1"), " "));
        failure(INVALID_INPUT, () -> new AdjustmentInput(null, n("1"), "reason"));
        failure(INVALID_INPUT, () -> new AdjustmentInput(AdjustmentType.AMOUNT, null, "reason"));
        failure(INVALID_INPUT, () -> calculate(null));
        failure(INVALID_INPUT, () -> new CalculationInput(null, List.of(), null));
        failure(INVALID_INPUT, () -> new CalculationInput(Arrays.asList((LineInput) null), List.of(), null));
        assertThat(amount("1.5000").requestedValue()).isEqualByComparingTo("1.5");
    }

    @Test void checksGrossOverflowBeforeDiscountEvenWhenFullyDiscounted() {
        var tooLarge = new LineInput(id(1), 101, n("999999999999"), true, List.of(), true);
        failure(MONEY_OVERFLOW, () -> run(List.of(tooLarge), List.of(), percent("100")));
        var a = new LineInput(id(1), 100, n("999999999999"), true, List.of(), true);
        failure(MONEY_OVERFLOW, () -> run(List.of(a, line(2, "100")), List.of(), percent("100")));
        var edge = run(List.of(a, line(2, "99")), List.of(), percent("100"));
        assertThat(edge.merchandiseGrossBeforeDiscount()).isEqualByComparingTo("99999999999999");
        assertThat(edge.discountTotal()).isEqualByComparingTo("99999999999999");
    }

    @Test void inputsAndOutputsAreDefensivelyCopiedAndRecalculationDoesNotMutatePriorResult() {
        var options = new ArrayList<OptionInput>();
        options.add(new OptionInput(id(9), n("1"), true));
        var a = new LineInput(id(1), 1, n("10"), true, options, true);
        options.clear();
        var lines = new ArrayList<>(List.of(a));
        var adjustments = new ArrayList<>(List.of(new LineAdjustment(id(1), amount("1"))));
        var input = new CalculationInput(lines, adjustments, null);
        lines.clear(); adjustments.clear();
        var original = calculate(input);
        assertThat(original.discountTotal()).isEqualByComparingTo("1");
        assertThat(original.merchandiseGrossBeforeDiscount()).isEqualByComparingTo("11");
        assertThatThrownBy(() -> input.lines().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> input.lineAdjustments().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> a.options().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> original.lines().clear()).isInstanceOf(UnsupportedOperationException.class);
        var replacement = run(input.lines(), List.of(new LineAdjustment(id(1), amount("2"))), null);
        assertThat(replacement.discountTotal()).isEqualByComparingTo("2");
        assertThat(calculate(input)).isEqualTo(original);
    }

    @Test void seededPermutationsConserveTotalsAndNeverCreateNegativeOrIneligibleDiscounts() {
        var random = new Random(3002);
        for (int trial = 0; trial < 150; trial++) {
            var lines = new ArrayList<LineInput>();
            var adjustments = new ArrayList<LineAdjustment>();
            for (int i = 1; i <= 30; i++) {
                lines.add(new LineInput(id(i), random.nextInt(4) + 1, BigDecimal.valueOf(random.nextInt(10000)),
                        random.nextBoolean(), List.of(), random.nextBoolean()));
                if (random.nextBoolean()) adjustments.add(new LineAdjustment(id(i), percent("33.33")));
            }
            var expected = run(lines, adjustments, percent("66.67"));
            Collections.shuffle(lines, random); Collections.shuffle(adjustments, random);
            assertThat(run(lines, adjustments, percent("66.67"))).isEqualTo(expected);
            BigDecimal allocated = BigDecimal.ZERO, discount = BigDecimal.ZERO, remaining = BigDecimal.ZERO;
            for (var result : expected.lines()) {
                assertThat(result.remainingGross()).isNotNegative();
                assertThat(result.totalDiscount()).isBetween(BigDecimal.ZERO, result.eligibleGross());
                assertThat(result.remainingGross().add(result.totalDiscount())).isEqualByComparingTo(result.originalGross());
                allocated = allocated.add(result.allocatedOrderDiscount());
                discount = discount.add(result.totalDiscount()); remaining = remaining.add(result.remainingGross());
                var source = lines.stream().filter(l -> l.orderItemId().equals(result.orderItemId())).findFirst().orElseThrow();
                if (!source.orderDiscountEligible()) assertThat(result.allocatedOrderDiscount()).isZero();
            }
            assertThat(allocated).isEqualByComparingTo(expected.orderDiscountEvaluation().applied());
            assertThat(discount).isEqualByComparingTo(expected.discountTotal());
            assertThat(remaining).isEqualByComparingTo(expected.merchandiseGrossAfterDiscount());
            assertThat(remaining.add(discount)).isEqualByComparingTo(expected.merchandiseGrossBeforeDiscount());
        }
    }
}
