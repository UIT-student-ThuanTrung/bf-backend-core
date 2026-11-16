package com.bf.recipe.consumption;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import static com.bf.recipe.consumption.QuantityFailure.Code.*;

/** N18-V1 computation limits. These do not select a quantum or activate an ingredient. */
final class QuantityResources {
    static final int DIGITS = 1024;
    static final int SCRATCH_DIGITS = 2048;
    static final int FACTORS = 64;
    static final int TERMS = 256;
    static final int INGREDIENTS = 128;
    private static final BigInteger STORED_BOUND = BigInteger.TEN.pow(DIGITS);
    private static final BigInteger SCRATCH_BOUND = BigInteger.TEN.pow(SCRATCH_DIGITS);
    private QuantityResources() {}

    static BigInteger bounded(BigInteger value, boolean scratch) {
        required(value);
        // Check bits before decimal conversion; never stringify an unbounded supplied integer.
        BigInteger bound = scratch ? SCRATCH_BOUND : STORED_BOUND;
        if (value.abs().bitLength() > bound.bitLength() || value.abs().compareTo(bound) >= 0)
            fail(EXACT_RESOURCE_LIMIT);
        return value;
    }

    static BigInteger multiply(BigInteger a, BigInteger b) {
        bounded(a, true); bounded(b, true);
        // Upper bound before allocation. A conservative rejection at the scratch boundary is intentional.
        if ((long) a.abs().bitLength() + b.abs().bitLength() > SCRATCH_BOUND.bitLength())
            fail(EXACT_RESOURCE_LIMIT);
        return bounded(a.multiply(b), true);
    }

    static BigInteger add(BigInteger a, BigInteger b) {
        bounded(a, true); bounded(b, true);
        if (Math.max(a.abs().bitLength(), b.abs().bitLength()) + 1 > SCRATCH_BOUND.bitLength())
            fail(EXACT_RESOURCE_LIMIT);
        return bounded(a.add(b), true);
    }

    static String text(String value) {
        if (value == null || value.isBlank()) fail(INVALID_QUANTITY);
        if (value.length() > 1024 || value.getBytes(StandardCharsets.UTF_8).length > 1024)
            fail(EXACT_RESOURCE_LIMIT);
        return value;
    }

    static <T> T required(T value) { if (value == null) fail(INVALID_QUANTITY); return value; }
    static void fail(QuantityFailure.Code code) { throw new QuantityFailure(code); }
}
