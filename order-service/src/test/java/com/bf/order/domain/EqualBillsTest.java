package com.bf.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

class EqualBillsTest {
    @Test
    void allocatesRemainderInPreviewOrder() {
        var bills = new EqualBills(new BigDecimal("100001.00"), 3);
        assertThat(bills.amount(3)).isEqualByComparingTo("33333");
        assertThat(bills.amount(1)).isEqualByComparingTo("33334");
        assertThat(bills.amount(2)).isEqualByComparingTo("33334");
    }

    @Test
    void preservesTotalAndPositiveWholeDongForEveryRemainder() {
        for (int people = 2; people <= 40; people++) {
            for (int remainder = 0; remainder < people; remainder++) {
                var total = BigDecimal.valueOf(people * 1000L + remainder);
                var bills = new EqualBills(total, people);
                var sum = BigDecimal.ZERO;
                for (int i = 1; i <= people; i++) {
                    var amount = bills.amount(i);
                    assertThat(amount.longValueExact()).isEqualTo(i <= remainder ? 1001 : 1000);
                    sum = sum.add(amount);
                }
                assertThat(sum).isEqualByComparingTo(total);
            }
        }
    }

    @Test
    void rejectsFractionalDongAndUnpayableBills() {
        assertThatThrownBy(() -> new EqualBills(new BigDecimal("3.01"), 2))
                .hasMessage("INVALID_MONEY");
        assertThatThrownBy(() -> new EqualBills(BigDecimal.TEN, 11))
                .hasMessage("INVALID_BILL_COUNT");
        assertThatThrownBy(() -> new EqualBills(BigDecimal.TEN, 1))
                .hasMessage("INVALID_BILL_COUNT");
        var bills = new EqualBills(BigDecimal.TEN, 2);
        assertThatThrownBy(() -> bills.amount(0)).hasMessage("INVALID_BILL_NUMBER");
        assertThatThrownBy(() -> bills.amount(3)).hasMessage("INVALID_BILL_NUMBER");
    }
}
