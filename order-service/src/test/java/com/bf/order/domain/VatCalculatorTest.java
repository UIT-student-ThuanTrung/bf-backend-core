package com.bf.order.domain;

import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class VatCalculatorTest {
    static VatCalculator.Basis line(String id, String gross, String rate) {
        return new VatCalculator.Basis(UUID.fromString("00000000-0000-0000-0000-" + id), new BigDecimal(gross), new BigDecimal(rate));
    }
    @Test void roundsOncePerRateRatherThanEachLine() {
        var result = VatCalculator.calculate(List.of(line("000000000001", "5", "10"), line("000000000002", "5", "10.0")));
        assertThat(result.groups()).hasSize(1);
        assertThat(result.gross()).isEqualByComparingTo("10");
        assertThat(result.vat()).isEqualByComparingTo("1");
        assertThat(result.net()).isEqualByComparingTo("9");
        assertThat(result.groups().getFirst().lines().stream().map(VatCalculator.Allocation::vat).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(result.vat());
    }
    @Test void roundsVatHalfUpRatherThanRoundingNetFirst() {
        var result = VatCalculator.calculate(List.of(line("000000000001", "11", "10")));
        assertThat(result.vat()).isEqualByComparingTo("1");
        // 1 VND gross at a deliberately supplied 100% rate has VAT exactly .5.
        assertThat(VatCalculator.calculate(List.of(line("000000000001", "1", "100"))).vat()).isEqualByComparingTo("1");
    }
    @Test void multipleRatesRemainSeparateIncludingExplicitZero() {
        var result = VatCalculator.calculate(List.of(line("000000000001", "108000", "8"),
                line("000000000002", "110000", "10"), line("000000000003", "900", "0")));
        assertThat(result.groups()).hasSize(3);
        assertThat(result.vat()).isEqualByComparingTo("18000");
        assertThat(result.net()).isEqualByComparingTo("200900");
        assertThat(result.roundingRule()).isEqualTo(VatCalculator.RULE);
    }
    @Test void largestRemainderAllocationIsStableAcrossInputOrder() {
        var first = line("000000000001", "5", "10"); var second = line("000000000002", "5", "10");
        var a = VatCalculator.calculate(List.of(first, second)); var b = VatCalculator.calculate(List.of(second, first));
        assertThat(a).isEqualTo(b);
        assertThat(a.groups().getFirst().lines().getFirst().vat()).isEqualByComparingTo("1");
    }
    @Test void allocationsConserveBothTotalsForManySmallAndLargeLines() {
        var input = new ArrayList<VatCalculator.Basis>();
        for (int i = 1; i <= 300; i++) input.add(new VatCalculator.Basis(new UUID(0, i), BigDecimal.valueOf(i * 137L), new BigDecimal("7.5")));
        var result = VatCalculator.calculate(input); var lines = result.groups().getFirst().lines();
        assertThat(lines.stream().map(VatCalculator.Allocation::vat).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(result.vat());
        assertThat(lines.stream().map(VatCalculator.Allocation::net).reduce(BigDecimal.ZERO, BigDecimal::add)).isEqualByComparingTo(result.net());
        assertThat(lines).allSatisfy(l -> assertThat(l.vat().add(l.net())).isEqualByComparingTo(l.gross()));
    }
    @Test void zeroAndEmptyInvoiceAreDefined() {
        assertThat(VatCalculator.calculate(List.of()).gross()).isZero();
        var zero = VatCalculator.calculate(List.of(line("000000000001", "0", "8")));
        assertThat(zero.vat()).isZero(); assertThat(zero.groups().getFirst().lines().getFirst().net()).isZero();
    }
    @Test void rejectsMissingRateFractionsNegativeOverflowAndDuplicates() {
        assertThatThrownBy(() -> new VatCalculator.Basis(UUID.randomUUID(), BigDecimal.ONE, null)).isInstanceOf(OrderFailure.class);
        for (String gross : List.of("-1", ".5", "100000000000000"))
            assertThatThrownBy(() -> line("000000000001", gross, "8")).isInstanceOf(OrderFailure.class);
        var l = line("000000000001", "1", "8");
        assertThatThrownBy(() -> VatCalculator.calculate(List.of(l, l))).isInstanceOf(OrderFailure.class);
    }
}
