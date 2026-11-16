package com.bf.recipe.consumption;

import java.lang.management.ManagementFactory;
import java.math.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.bf.recipe.consumption.ConsumptionQuantityCalculator.*;

/** Reproducible JDK arithmetic workload, not a database/transport/E2E benchmark or SLA. */
class QuantityResourceTest {
    static Set<BigInteger> adversarialFactors() {
        var factors = new TreeSet<BigInteger>();
        BigInteger product = BigInteger.valueOf(1000), candidate = new BigInteger("999999999989");
        while (factors.size() < 64) {
            if (candidate.gcd(product).equals(BigInteger.ONE)) {
                factors.add(candidate); product = product.multiply(candidate);
            }
            candidate = candidate.subtract(BigInteger.TWO);
        }
        return factors;
    }

    @Test void maximumFactorDomainHasProvedLifetimeBound() {
        var domain = NumericDomain.create(new UUID(0, 1), "g", "domain-v1", adversarialFactors());
        assertThat(domain.commonDenominator().toString()).hasSize(771);
        assertThat(domain.commonDenominator()).isLessThan(BigInteger.TEN.pow(771));
        var saved = domain.factors();
        for (int i = 0; i < 1000; i++) {
            var next = domain.extend("review-" + i, Set.of(saved.iterator().next()));
            assertThat(next.commonDenominator()).isEqualTo(domain.commonDenominator());
        }
        assertThat(domain.factors()).hasSize(64);
    }

    @Test void hundredThousandEventsConserveWithoutResidualDenominatorGrowthPastDomain() {
        UUID ingredient = new UUID(0, 1);
        var domain = NumericDomain.create(ingredient, "g", "domain-v1", adversarialFactors());
        var quantum = new ExactQuantity(BigInteger.ONE, BigInteger.valueOf(1000));
        var policies = Map.of(ingredient, new Policy(domain, "policy-v1", quantum));
        var factors = new ArrayList<>(domain.factors());
        var terms = new ArrayList<Term>();
        for (int i = 0; i < 256; i++) terms.add(new Term(new UUID(0, i + 1), ingredient, IngredientKind.RAW,
                "g", BigDecimal.valueOf(i + 1, 3), new BigDecimal(".01"), new BigDecimal(factors.get(i % 64), 4)));
        // Warm up the same operations, using a fresh explicit prior state each time.
        for (int i = 0; i < 2000; i++) calculate(1, List.of(terms.get(i % 256)), policies,
                Map.of(ingredient, ExactQuantity.ZERO), Map.of(ingredient, BigDecimal.ZERO));
        var threadBean = ManagementFactory.getThreadMXBean();
        var allocationBean = threadBean instanceof com.sun.management.ThreadMXBean bean
                && bean.isThreadAllocatedMemorySupported() ? bean : null;
        if (allocationBean != null && !allocationBean.isThreadAllocatedMemoryEnabled()) allocationBean.setThreadAllocatedMemoryEnabled(true);
        long threadId = Thread.currentThread().threadId();
        long allocatedBefore = allocationBean == null ? -1 : allocationBean.getThreadAllocatedBytes(threadId);
        long cpuBefore = threadBean.isCurrentThreadCpuTimeSupported() ? threadBean.getCurrentThreadCpuTime() : -1;
        long gcBefore = ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b -> Math.max(0, b.getCollectionCount())).sum();
        long start = System.nanoTime();
        ExactQuantity residual = ExactQuantity.ZERO;
        BigDecimal balance = BigDecimal.ZERO;
        BigInteger exactCoefficient = BigInteger.ZERO, postedCoefficient = BigInteger.ZERO;
        int maxNumeratorDigits = 0, maxDenominatorDigits = 0;
        for (int i = 0; i < 100000; i++) {
            var line = calculate(1, List.of(terms.get(i % 256)), policies,
                    Map.of(ingredient, residual), Map.of(ingredient, balance)).lines().getFirst();
            residual = line.residualAfter(); balance = line.balanceAfter();
            exactCoefficient = exactCoefficient.add(line.exact().coefficient(domain.commonDenominator()));
            postedCoefficient = postedCoefficient.add(line.postedQuantity().unscaledValue()
                    .multiply(domain.commonDenominator().divide(BigInteger.valueOf(1000))));
            maxNumeratorDigits = Math.max(maxNumeratorDigits, residual.numerator().abs().toString().length());
            maxDenominatorDigits = Math.max(maxDenominatorDigits, residual.denominator().toString().length());
        }
        long elapsed = System.nanoTime() - start;
        long allocated = allocationBean == null ? -1 : allocationBean.getThreadAllocatedBytes(threadId) - allocatedBefore;
        long cpu = cpuBefore < 0 ? -1 : threadBean.getCurrentThreadCpuTime() - cpuBefore;
        long gc = ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b -> Math.max(0, b.getCollectionCount())).sum() - gcBefore;
        assertThat(exactCoefficient.subtract(postedCoefficient)).isEqualTo(residual.coefficient(domain.commonDenominator()));
        assertThat(maxNumeratorDigits).isLessThanOrEqualTo(1024);
        assertThat(maxDenominatorDigits).isLessThanOrEqualTo(771);
        assertThat(residual.numerator().abs().multiply(BigInteger.valueOf(2000))).isLessThanOrEqualTo(residual.denominator());
        System.out.printf(Locale.ROOT,
                "US18_NUMERIC_SOAK events=100000 factors=64 domainDigits=771 maxNumeratorDigits=%d maxDenominatorDigits=%d elapsedNanos=%d cpuNanos=%d threadAllocatedBytes=%d gcCollections=%d%n",
                maxNumeratorDigits, maxDenominatorDigits, elapsed, cpu, allocated, gc);
    }
}
