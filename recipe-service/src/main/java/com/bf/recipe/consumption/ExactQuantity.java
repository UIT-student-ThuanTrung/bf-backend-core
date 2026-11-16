package com.bf.recipe.consumption;

import java.math.BigInteger;
import static com.bf.recipe.consumption.QuantityResources.*;
import static com.bf.recipe.consumption.QuantityFailure.Code.*;

/** Reduced rational quantity. No decimal approximation is used for stock arithmetic. */
public record ExactQuantity(BigInteger numerator, BigInteger denominator) {
    public static final ExactQuantity ZERO = new ExactQuantity(BigInteger.ZERO, BigInteger.ONE);

    public ExactQuantity {
        if (numerator == null || denominator == null || denominator.signum() <= 0) fail(INVALID_RATIONAL);
        bounded(numerator, false); bounded(denominator, false);
        BigInteger divisor = numerator.gcd(denominator);
        numerator = numerator.divide(divisor);
        denominator = denominator.divide(divisor);
    }

    /** Wire input is canonical; reject alternate encodings instead of silently changing a fingerprint. */
    public static ExactQuantity parse(String numerator, String denominator) {
        BigInteger n = integer(numerator, true), d = integer(denominator, false);
        if (d.signum() <= 0 || !n.gcd(d).equals(BigInteger.ONE)) fail(INVALID_RATIONAL);
        return new ExactQuantity(n, d);
    }

    private static BigInteger integer(String value, boolean signed) {
        if (value == null || value.isEmpty()) fail(INVALID_RATIONAL);
        int start = signed && value.charAt(0) == '-' ? 1 : 0;
        int digits = value.length() - start;
        if (digits > DIGITS) fail(EXACT_RESOURCE_LIMIT);
        if (digits == 0 || (digits > 1 && value.charAt(start) == '0') || value.equals("-0")) fail(INVALID_RATIONAL);
        for (int i = start; i < value.length(); i++)
            if (value.charAt(i) < '0' || value.charAt(i) > '9') fail(INVALID_RATIONAL);
        return new BigInteger(value);
    }

    public String numeratorText() { return numerator.toString(); }
    public String denominatorText() { return denominator.toString(); }

    public ExactQuantity plus(ExactQuantity other) {
        required(other);
        BigInteger gcd = denominator.gcd(other.denominator);
        BigInteger left = other.denominator.divide(gcd), right = denominator.divide(gcd);
        BigInteger n = add(multiply(numerator, left), multiply(other.numerator, right));
        BigInteger d = multiply(denominator, left);
        // Reduce scratch intermediates before enforcing the stored bound.
        BigInteger reduction = n.gcd(d);
        return new ExactQuantity(n.divide(reduction), d.divide(reduction));
    }

    public ExactQuantity minus(ExactQuantity other) {
        required(other);
        return plus(new ExactQuantity(other.numerator.negate(), other.denominator));
    }

    /** Exact coefficient in a validated common denominator; never rounds. */
    public BigInteger coefficient(BigInteger commonDenominator) {
        bounded(commonDenominator, false);
        if (commonDenominator.signum() <= 0 || commonDenominator.remainder(denominator).signum() != 0)
            fail(UNIT_POLICY_MISMATCH);
        return bounded(multiply(numerator, commonDenominator.divide(denominator)), false);
    }
}
