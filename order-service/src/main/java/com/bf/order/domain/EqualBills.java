package com.bf.order.domain;

import java.math.BigDecimal;

/** UC-14. One-based bill numbers follow the confirmed preview order. */
public record EqualBills(BigDecimal total, int people) {
    public EqualBills {
        total = VatCalculator.money(total);
        if (people < 2 || total.compareTo(BigDecimal.valueOf(people)) < 0) {
            throw new OrderFailure(400, "INVALID_BILL_COUNT");
        }
    }

    public BigDecimal amount(int number) {
        if (number < 1 || number > people) {
            throw new OrderFailure(400, "INVALID_BILL_NUMBER");
        }
        long dong = total.longValueExact();
        return BigDecimal.valueOf(dong / people + (number <= dong % people ? 1 : 0));
    }
}
