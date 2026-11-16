package com.bf.recipe.consumption;

import java.math.BigInteger;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.bf.recipe.consumption.QuantityFailure.Code.*;

class ExactQuantityTest {
    static BigInteger b(long n) { return BigInteger.valueOf(n); }
    static ExactQuantity q(long n, long d) { return new ExactQuantity(b(n), b(d)); }
    static void failure(QuantityFailure.Code code, Runnable run) {
        assertThatThrownBy(run::run).isInstanceOfSatisfying(QuantityFailure.class,
                ex -> assertThat(ex.code()).isEqualTo(code));
    }

    @Test void reducesAndUsesOneCanonicalZero() {
        assertThat(q(2, 6)).isEqualTo(q(1, 3));
        assertThat(q(-2, 6)).isEqualTo(q(-1, 3));
        assertThat(q(0, 77)).isEqualTo(ExactQuantity.ZERO);
        assertThat(q(1, 3).numeratorText()).isEqualTo("1");
        assertThat(q(1, 3).denominatorText()).isEqualTo("3");
    }
    @Test void wireParserRejectsNonCanonicalOrUnreducedValues() {
        for (String numerator : List.of("", "-", "+1", "01", "-0", "1.0", "1e1", " 1", "١", "1\n"))
            failure(INVALID_RATIONAL, () -> ExactQuantity.parse(numerator, "3"));
        for (String denominator : List.of("0", "-1", "+3", "03", "3.0", "3 "))
            failure(INVALID_RATIONAL, () -> ExactQuantity.parse("1", denominator));
        failure(INVALID_RATIONAL, () -> ExactQuantity.parse("2", "6"));
        failure(INVALID_RATIONAL, () -> ExactQuantity.parse("0", "3"));
        assertThat(ExactQuantity.parse("-1", "3")).isEqualTo(q(-1, 3));
        assertThat(ExactQuantity.parse("0", "1")).isEqualTo(ExactQuantity.ZERO);
    }
    @Test void validatesMissingAndNonPositiveDenominator() {
        failure(INVALID_RATIONAL, () -> new ExactQuantity(null, b(1)));
        failure(INVALID_RATIONAL, () -> q(1, 0));
        failure(INVALID_RATIONAL, () -> q(1, -2));
        failure(INVALID_RATIONAL, () -> ExactQuantity.parse(null, "1"));
    }
    @Test void boundIsCheckedBeforeUnboundedParsingOrNormalizing() {
        String limit = "9".repeat(1024);
        assertThat(ExactQuantity.parse(limit, "1").numeratorText()).hasSize(1024);
        failure(EXACT_RESOURCE_LIMIT, () -> ExactQuantity.parse("1".repeat(1025), "1"));
        failure(EXACT_RESOURCE_LIMIT, () -> ExactQuantity.parse("1", "1".repeat(1025)));
        failure(EXACT_RESOURCE_LIMIT, () -> new ExactQuantity(BigInteger.TEN.pow(100000), BigInteger.ONE));
    }
    @Test void arithmeticNeverRoundsThirdsOrSignedResiduals() {
        var third = q(1, 3);
        assertThat(third.plus(third).plus(third)).isEqualTo(q(1, 1));
        assertThat(third.minus(q(333, 1000))).isEqualTo(q(1, 3000));
        assertThat(q(-1, 2000).plus(q(1, 1000))).isEqualTo(q(1, 2000));
        assertThat(third.minus(third)).isEqualTo(ExactQuantity.ZERO);
    }
    @Test void reductionOccursBeforeStoredBoundOnArithmeticResult() {
        BigInteger large = BigInteger.TEN.pow(900).subtract(BigInteger.ONE);
        var a = new ExactQuantity(BigInteger.ONE, large);
        assertThat(a.plus(a)).isEqualTo(new ExactQuantity(b(2), large));
        var max = new ExactQuantity(BigInteger.TEN.pow(1024).subtract(BigInteger.ONE), BigInteger.ONE);
        failure(EXACT_RESOURCE_LIMIT, () -> max.plus(q(1, 1)));
    }
    @Test void coefficientsMustBeExactlyRepresentableInDomain() {
        assertThat(q(1, 3).coefficient(b(3000))).isEqualTo(b(1000));
        failure(UNIT_POLICY_MISMATCH, () -> q(1, 3).coefficient(b(1000)));
        failure(UNIT_POLICY_MISMATCH, () -> q(1, 3).coefficient(b(0)));
    }
    @Test void scratchProductsAreBoundedBeforeAllocation() {
        failure(EXACT_RESOURCE_LIMIT, () -> QuantityResources.multiply(BigInteger.TEN.pow(1500), BigInteger.TEN.pow(1500)));
        failure(EXACT_RESOURCE_LIMIT, () -> QuantityResources.add(BigInteger.TEN.pow(3000), b(1)));
    }
    @Test void domainIsImmutableAndPreservesAllHistoricalFactors() {
        var factors = new HashSet<>(Set.of(b(3), b(7)));
        var domain = NumericDomain.create(new UUID(0, 1), "g", "d1", factors);
        factors.clear();
        assertThat(domain.factors()).containsExactly(b(3), b(7));
        assertThat(domain.commonDenominator()).isEqualTo(b(21000));
        assertThatThrownBy(() -> domain.factors().clear()).isInstanceOf(UnsupportedOperationException.class);
        var next = domain.extend("d2", Set.of(b(11)));
        assertThat(next.factors()).containsExactly(b(3), b(7), b(11));
        assertThat(next.commonDenominator().remainder(domain.commonDenominator())).isZero();
        assertThat(domain.factors()).doesNotContain(b(11));
        failure(UNIT_POLICY_MISMATCH, () -> domain.extend("d1", Set.of(b(11))));
    }
    @Test void domainRejectsInvalidMissingUnknownAndTooManyFactors() {
        UUID id = new UUID(0, 1);
        failure(UNIT_POLICY_UNAPPROVED, () -> NumericDomain.create(id, "g", "d1", Set.of()));
        failure(INVALID_QUANTITY, () -> NumericDomain.create(id, "g", "d1", Set.of(b(0))));
        failure(INVALID_QUANTITY, () -> NumericDomain.create(id, "g", "d1", Set.of(BigInteger.TEN.pow(12))));
        var many = new HashSet<BigInteger>(); for (int i = 1; i <= 65; i++) many.add(b(i));
        failure(EXACT_RESOURCE_LIMIT, () -> NumericDomain.create(id, "g", "d1", many));
        var d = NumericDomain.create(id, "g", "d1", Set.of(b(3)));
        failure(UNIT_POLICY_MISMATCH, () -> d.requireFactor(b(5)));
        failure(UNIT_POLICY_MISMATCH, () -> new NumericDomain(id, "g", "d1", Set.of(b(3)), b(1000)));
        failure(EXACT_RESOURCE_LIMIT, () -> NumericDomain.create(id, "g".repeat(1025), "d1", Set.of(b(3))));
    }
}
