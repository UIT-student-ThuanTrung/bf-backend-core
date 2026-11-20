package com.bf.order.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import static com.bf.order.domain.PricingCalculationFailure.Code.*;

/** Numeric bounds of the detached US-30 mapping, not persistence column changes. */
final class CalculationNumbers {
    private static final BigDecimal LIMIT = new BigDecimal("99999999999999");
    private CalculationNumbers() {}

    static BigDecimal decimal(BigDecimal value, int integers, int fractions, boolean signed) {
        if (value == null || (!signed && value.signum() < 0)) fail(INVALID_INPUT);
        BigDecimal normalized = value.stripTrailingZeros();
        if (normalized.scale() > fractions || normalized.abs().compareTo(BigDecimal.TEN.pow(integers)) >= 0)
            fail(INVALID_PRECISION);
        return value.setScale(Math.max(0, normalized.scale()), RoundingMode.UNNECESSARY);
    }

    static BigDecimal money(BigDecimal value) {
        if (value.signum() < 0) fail(INVALID_INPUT);
        if (value.compareTo(LIMIT) > 0) fail(MONEY_OVERFLOW);
        return value.setScale(0, RoundingMode.UNNECESSARY);
    }

    static BigDecimal percentage(BigDecimal basis, BigDecimal rate) {
        return basis.multiply(rate).movePointLeft(2).setScale(0, RoundingMode.HALF_UP);
    }

    static <T> T required(T value) {
        if (value == null) fail(INVALID_INPUT);
        return value;
    }

    static String text(String value) {
        if (value == null || value.isBlank()) fail(INVALID_INPUT);
        return value;
    }

    static void fail(PricingCalculationFailure.Code code) { throw new PricingCalculationFailure(code); }
}
