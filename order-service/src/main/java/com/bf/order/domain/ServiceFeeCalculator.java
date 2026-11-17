package com.bf.order.domain;

import java.math.BigDecimal;
import java.util.Optional;
import static com.bf.order.domain.CalculationNumbers.*;
import static com.bf.order.domain.PricingCalculationFailure.Code.*;

/** M30-A5: multiplies an explicit caller-selected post-discount basis; no fee VAT or billing total. */
public final class ServiceFeeCalculator {
    public static final String RULE = "EXPLICIT_BASIS_PERCENT_HALF_UP_VND_V1";
    public enum Mode { DISABLED, UNAVAILABLE, ENABLED }
    public enum OrderType { DINE_IN, TAKEAWAY }
    private ServiceFeeCalculator() {}

    /** Non-enabled modes must not carry an invented numeric basis or rate. */
    public record FeeInput(OrderType orderType, Mode mode, String policyVersion,
                           BigDecimal rate, BigDecimal basis, String basisLabel) {
        public FeeInput {
            required(orderType); required(mode);
            if (mode != Mode.UNAVAILABLE) policyVersion = text(policyVersion);
            if (mode == Mode.ENABLED) {
                rate = decimal(rate, 10, 2, false);
                basis = money(decimal(basis, 14, 0, false));
                basisLabel = text(basisLabel);
            } else if (rate != null || basis != null || basisLabel != null) fail(INVALID_INPUT);
        }
    }

    /** Empty amount means unknown, never a fee of zero. This is not a final financial snapshot. */
    public record FeeResult(String roundingRule, FeeInput input, Optional<BigDecimal> amount) {
        public FeeResult { required(input); required(amount); }
    }

    public static FeeResult calculate(FeeInput input) {
        required(input);
        Optional<BigDecimal> amount = switch (input.mode()) {
            case UNAVAILABLE -> Optional.empty();
            case DISABLED -> Optional.of(BigDecimal.ZERO);
            case ENABLED -> Optional.of(money(percentage(input.basis(), input.rate())));
        };
        return new FeeResult(RULE, input, amount);
    }
}
