package com.bf.order.domain;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.bf.order.domain.ServiceFeeCalculator.*;
import static com.bf.order.domain.ManualDiscountCalculatorTest.failure;
import static com.bf.order.domain.PricingCalculationFailure.Code.*;

class ServiceFeeCalculatorTest {
    static BigDecimal n(String value) { return new BigDecimal(value); }

    @Test void disabledRequiresPolicyAndUnavailableRemainsUnknown() {
        var disabled = calculate(new FeeInput(OrderType.TAKEAWAY, Mode.DISABLED, "branch-policy-v7", null, null, null));
        var unavailable = calculate(new FeeInput(OrderType.TAKEAWAY, Mode.UNAVAILABLE, null, null, null, null));
        assertThat(disabled.amount()).contains(BigDecimal.ZERO);
        assertThat(unavailable.amount()).isEmpty();
        assertThat(disabled.input().mode()).isEqualTo(Mode.DISABLED);
        assertThat(disabled.roundingRule()).isEqualTo(RULE);
        failure(INVALID_INPUT, () -> new FeeInput(OrderType.DINE_IN, Mode.DISABLED, null, null, null, null));
    }

    @Test void multipliesExplicitBasisHalfUpAndDoesNotInferPolicyFromOrderType() {
        for (var type : OrderType.values()) {
            var input = new FeeInput(type, Mode.ENABLED, "v7", n("6.25"), n("8"), "caller-selected-post-discount-basis");
            var result = calculate(input);
            assertThat(result.amount().orElseThrow()).isEqualByComparingTo("1");
            assertThat(result.input()).isEqualTo(input);
            assertThat(calculate(new FeeInput(type, Mode.ENABLED, "v7", n("0"), n("8"), "explicit-basis")).amount())
                    .contains(BigDecimal.ZERO);
        }
    }

    @Test void checksMissingInvalidInputsRatherThanGuessingZero() {
        failure(INVALID_INPUT, () -> calculate(null));
        failure(INVALID_INPUT, () -> new FeeInput(null, Mode.UNAVAILABLE, null, null, null, null));
        failure(INVALID_INPUT, () -> new FeeInput(OrderType.DINE_IN, null, null, null, null, null));
        failure(INVALID_INPUT, () -> new FeeInput(OrderType.DINE_IN, Mode.ENABLED, "v", null, n("1"), "gross"));
        failure(INVALID_INPUT, () -> new FeeInput(OrderType.DINE_IN, Mode.ENABLED, "v", n("1"), null, "gross"));
        failure(INVALID_INPUT, () -> new FeeInput(OrderType.DINE_IN, Mode.ENABLED, "v", n("1"), n("1"), " "));
        failure(INVALID_INPUT, () -> new FeeInput(OrderType.DINE_IN, Mode.ENABLED, " ", n("1"), n("1"), "gross"));
        failure(INVALID_INPUT, () -> new FeeInput(OrderType.DINE_IN, Mode.ENABLED, "v", n("-1"), n("1"), "gross"));
        failure(INVALID_PRECISION, () -> new FeeInput(OrderType.DINE_IN, Mode.ENABLED, "v", n("1.001"), n("1"), "gross"));
        failure(INVALID_PRECISION, () -> new FeeInput(OrderType.DINE_IN, Mode.ENABLED, "v", n("1"), n("1.5"), "gross"));
        for (var mode : new Mode[] { Mode.DISABLED, Mode.UNAVAILABLE })
            failure(INVALID_INPUT, () -> new FeeInput(OrderType.DINE_IN, mode, "v", n("1"), n("1"), "gross"));
    }

    @Test void outputBoundsAreCheckedWithoutClampingFeeOrDefaultingTax() {
        var edge = calculate(new FeeInput(OrderType.DINE_IN, Mode.ENABLED, "v", n("100"), n("99999999999999"), "explicit"));
        assertThat(edge.amount().orElseThrow()).isEqualByComparingTo("99999999999999");
        failure(MONEY_OVERFLOW, () -> calculate(new FeeInput(OrderType.DINE_IN, Mode.ENABLED, "v", n("100.01"), n("99999999999999"), "explicit")));
        var zero = calculate(new FeeInput(OrderType.DINE_IN, Mode.ENABLED, "v", n("9999999999.99"), n("0"), "explicit"));
        assertThat(zero.amount()).contains(BigDecimal.ZERO);
    }
}
