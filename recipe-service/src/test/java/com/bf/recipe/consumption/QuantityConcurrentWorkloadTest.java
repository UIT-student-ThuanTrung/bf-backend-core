package com.bf.recipe.consumption;

import java.lang.management.ManagementFactory;
import java.math.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.bf.recipe.consumption.ConsumptionQuantityCalculator.*;

/** Synthetic bounded core workload; no SQL concurrency, production traffic or latency SLA. */
class QuantityConcurrentWorkloadTest {
    record Observation(long allocatedBytes, int maxRationalChars) {}

    @Test void independentStreamsShareImmutablePoliciesAtMaximumVectorWidth() throws Exception {
        var factors = new ArrayList<>(QuantityResourceTest.adversarialFactors());
        var policies = new HashMap<UUID, Policy>();
        var quantum = new ExactQuantity(BigInteger.ONE, BigInteger.valueOf(1000));
        for (int i = 1; i <= 128; i++) {
            UUID id = new UUID(0, i);
            policies.put(id, new Policy(NumericDomain.create(id, "g", "domain-fixture",
                    Set.copyOf(factors)), "policy-fixture", quantum));
        }
        var sharedPolicies = Map.copyOf(policies);
        // Every event has 256 terms / 128 ingredients; over 32 events all 64
        // admitted historical factors occur for each ingredient. No inferred policy.
        var events = new ArrayList<List<Term>>();
        for (int event = 0; event < 32; event++) {
            var terms = new ArrayList<Term>();
            for (int i = 1; i <= 128; i++) for (int term = 0; term < 2; term++) {
                terms.add(new Term(new UUID(event + 1, i * 2L + term), new UUID(0, i),
                        IngredientKind.RAW, "g", new BigDecimal("1.000"), new BigDecimal("0.01"),
                        new BigDecimal(factors.get(event * 2 + term), 4)));
            }
            events.add(List.copyOf(terms));
        }
        var sharedEvents = List.copyOf(events);
        var ready = new CountDownLatch(4);
        var start = new CountDownLatch(1);
        var heapPools = ManagementFactory.getMemoryPoolMXBeans().stream()
                .filter(p -> p.getType() == java.lang.management.MemoryType.HEAP).toList();
        heapPools.forEach(p -> p.resetPeakUsage());
        long heapBefore = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        long began = System.nanoTime();
        var observations = new ArrayList<Observation>();
        try (var executor = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<Future<Observation>>();
            for (int worker = 0; worker < 4; worker++) futures.add(executor.submit(() -> {
                var bean = ManagementFactory.getThreadMXBean();
                var allocation = bean instanceof com.sun.management.ThreadMXBean b
                        && b.isThreadAllocatedMemorySupported() ? b : null;
                if (allocation != null && !allocation.isThreadAllocatedMemoryEnabled())
                    allocation.setThreadAllocatedMemoryEnabled(true);
                long thread = Thread.currentThread().threadId();
                long before = allocation == null ? -1 : allocation.getThreadAllocatedBytes(thread);
                var residuals = new HashMap<UUID, ExactQuantity>();
                var balances = new HashMap<UUID, BigDecimal>();
                sharedPolicies.keySet().forEach(id -> { residuals.put(id, ExactQuantity.ZERO); balances.put(id, BigDecimal.ZERO); });
                int maxChars = 0;
                ready.countDown();
                if (!start.await(30, TimeUnit.SECONDS)) throw new AssertionError("start latch timed out");
                for (var terms : sharedEvents) {
                    var result = calculate(1, terms, sharedPolicies, residuals, balances);
                    assertThat(result.lines()).hasSize(128);
                    for (var line : result.lines()) {
                        var posted = new ExactQuantity(line.postedQuantity().unscaledValue(), BigInteger.valueOf(1000));
                        assertThat(line.residualBefore().plus(line.exact()).minus(posted)).isEqualTo(line.residualAfter());
                        var r = line.residualAfter();
                        assertThat(r.numerator().abs().multiply(BigInteger.valueOf(2000))).isLessThanOrEqualTo(r.denominator());
                        residuals.put(line.ingredientId(), r);
                        balances.put(line.ingredientId(), line.balanceAfter());
                        maxChars = Math.max(maxChars, r.numerator().toString().length() + r.denominator().toString().length());
                    }
                }
                return new Observation(allocation == null ? -1 : allocation.getThreadAllocatedBytes(thread) - before, maxChars);
            }));
            assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (var future : futures) observations.add(future.get(120, TimeUnit.SECONDS));
        } finally { start.countDown(); }
        long elapsed = System.nanoTime() - began;
        long allocated = observations.stream().anyMatch(o -> o.allocatedBytes() < 0) ? -1
                : observations.stream().mapToLong(Observation::allocatedBytes).sum();
        long peakPools = heapPools.stream().mapToLong(p -> p.getPeakUsage().getUsed()).sum();
        // Pool peaks need not occur simultaneously. Neither this measurement nor
        // rational character lengths are retained heap, PostgreSQL row size or WAL.
        System.out.printf(Locale.ROOT,
                "US18_CONCURRENT_FIXTURE workers=4 eventsPerWorker=32 ingredients=128 terms=256 factors=64 elapsedNanos=%d workerAllocatedBytes=%d heapBeforeBytes=%d sumHeapPoolPeakBytes=%d maxResidualPairChars=%d%n",
                elapsed, allocated, heapBefore, peakPools,
                observations.stream().mapToInt(Observation::maxRationalChars).max().orElseThrow());
        assertThat(sharedPolicies).hasSize(128);
        assertThat(sharedEvents).allSatisfy(terms -> assertThat(terms).hasSize(256));
    }
}
