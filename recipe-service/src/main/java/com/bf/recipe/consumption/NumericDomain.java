package com.bf.recipe.consumption;

import java.math.BigInteger;
import java.util.*;
import static com.bf.recipe.consumption.QuantityResources.*;
import static com.bf.recipe.consumption.QuantityFailure.Code.*;

/** Immutable mathematical domain, not evidence of Inventory policy approval. */
public record NumericDomain(UUID ingredientId, String stockUnit, String revision,
                            Set<BigInteger> factors, BigInteger commonDenominator) {
    private static final BigInteger THOUSAND = BigInteger.valueOf(1000);
    private static final BigInteger FACTOR_BOUND = BigInteger.TEN.pow(12);

    public NumericDomain {
        required(ingredientId); stockUnit = text(stockUnit); revision = text(revision);
        required(factors);
        if (factors.isEmpty()) fail(UNIT_POLICY_UNAPPROVED);
        if (factors.size() > FACTORS) fail(EXACT_RESOURCE_LIMIT);
        var copy = new TreeSet<BigInteger>();
        BigInteger lcm = BigInteger.ONE;
        for (BigInteger factor : factors) {
            bounded(factor, false);
            if (factor.signum() <= 0 || factor.compareTo(FACTOR_BOUND) >= 0) fail(INVALID_QUANTITY);
            copy.add(factor);
            lcm = bounded(multiply(lcm.divide(lcm.gcd(factor)), factor), false);
        }
        BigInteger computed = bounded(multiply(THOUSAND, lcm), false);
        if (commonDenominator != null && !commonDenominator.equals(computed)) fail(UNIT_POLICY_MISMATCH);
        commonDenominator = computed;
        factors = Collections.unmodifiableSortedSet(copy);
    }

    public static NumericDomain create(UUID ingredient, String unit, String revision, Set<BigInteger> factors) {
        return new NumericDomain(ingredient, unit, revision, factors, null);
    }

    public void requireFactor(BigInteger factor) {
        if (!factors.contains(factor)) fail(UNIT_POLICY_MISMATCH);
    }

    /** Never evict historical factors or reset the residual to admit a new recipe. */
    public NumericDomain extend(String nextRevision, Set<BigInteger> additionalFactors) {
        text(nextRevision); required(additionalFactors);
        if (revision.equals(nextRevision)) fail(UNIT_POLICY_MISMATCH);
        if (additionalFactors.size() > FACTORS) fail(EXACT_RESOURCE_LIMIT);
        var union = new HashSet<>(factors); union.addAll(additionalFactors);
        return create(ingredientId, stockUnit, nextRevision, union);
    }
}
