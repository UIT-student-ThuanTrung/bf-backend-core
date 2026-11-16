package com.bf.recipe.consumption;

import java.math.*;
import java.util.*;
import static com.bf.recipe.consumption.QuantityResources.*;
import static com.bf.recipe.consumption.QuantityFailure.Code.*;

/** A2.1 detached engine. It neither resolves owners nor authorizes/binds/posts stock. */
public final class ConsumptionQuantityCalculator {
    public static final String RULE = "US18_RATIONAL_DOMAIN_HALF_UP_QUANTUM_V1";
    private static final BigInteger THOUSAND = BigInteger.valueOf(1000);
    private static final BigDecimal LEDGER_LIMIT = new BigDecimal("999999999.999");
    private ConsumptionQuantityCalculator() {}

    public enum IngredientKind { RAW, SEMI_FINISHED }
    /** Quantity is the already normalized effective Recipe quantity after option replacement. */
    public record Term(UUID termId, UUID ingredientId, IngredientKind kind, String stockUnit,
                       BigDecimal effectiveQuantity, BigDecimal wastePct, BigDecimal conversionFactor) {
        public Term {
            required(termId); required(ingredientId); required(kind); stockUnit = text(stockUnit);
            effectiveQuantity = decimal(effectiveQuantity, 12, 3, true);
            wastePct = decimal(wastePct, 5, 2, true);
            if (wastePct.compareTo(new BigDecimal("100")) > 0) fail(INVALID_QUANTITY);
            conversionFactor = decimal(conversionFactor, 12, 4, false);
        }
    }

    /** Caller supplies policy and certified prior state explicitly; absence never implies quantum/dust zero. */
    public record Policy(NumericDomain domain, String revision, ExactQuantity quantum) {
        public Policy {
            required(domain); revision = text(revision); required(quantum);
            if (quantum.numerator().signum() <= 0) fail(UNIT_POLICY_UNAPPROVED);
            BigInteger[] units = quantum.numerator().multiply(THOUSAND).divideAndRemainder(quantum.denominator());
            if (units[1].signum() != 0 || units[0].compareTo(new BigInteger("999999999999")) > 0)
                fail(UNIT_POLICY_MISMATCH);
            quantum.coefficient(domain.commonDenominator());
        }
    }

    public record Line(UUID ingredientId, String stockUnit, String policyRevision, String numericDomainRevision,
                       ExactQuantity exact, ExactQuantity residualBefore, ExactQuantity residualAfter,
                       BigDecimal postedQuantity, BigDecimal balanceBefore, BigDecimal balanceAfter) {}
    public record Result(String calculationRule, List<Line> lines) {
        public Result { lines = List.copyOf(lines); }
    }

    public static Result calculate(int quantityDelta, List<Term> terms, Map<UUID, Policy> policies,
                                   Map<UUID, ExactQuantity> residuals, Map<UUID, BigDecimal> balances) {
        if (quantityDelta < 1) fail(INVALID_QUANTITY);
        required(terms); required(policies); required(residuals); required(balances);
        if (terms.size() > TERMS || policies.size() > INGREDIENTS || residuals.size() > INGREDIENTS
                || balances.size() > INGREDIENTS) fail(EXACT_RESOURCE_LIMIT);
        terms.forEach(QuantityResources::required);
        terms = List.copyOf(terms);
        var ids = new HashSet<UUID>();
        var totals = new TreeMap<UUID, BigInteger>(Comparator.comparing(UUID::toString));
        for (Term term : terms) {
            required(term);
            if (!ids.add(term.termId())) fail(DUPLICATE_TERM);
            if (term.kind() != IngredientKind.RAW) fail(UNSUPPORTED_INGREDIENT_KIND);
            Policy policy = policies.get(term.ingredientId());
            if (policy == null) fail(UNIT_POLICY_UNAPPROVED);
            if (!term.ingredientId().equals(policy.domain().ingredientId())
                    || !term.stockUnit().equals(policy.domain().stockUnit())) fail(UNIT_POLICY_MISMATCH);
            BigInteger c = term.conversionFactor().unscaledValue();
            policy.domain().requireFactor(c);
            BigInteger numerator = multiply(multiply(term.effectiveQuantity().unscaledValue(),
                    BigInteger.valueOf(quantityDelta)), BigInteger.valueOf(10000).add(term.wastePct().unscaledValue()));
            var exact = new ExactQuantity(numerator, multiply(THOUSAND, c));
            BigInteger coefficient = exact.coefficient(policy.domain().commonDenominator());
            totals.merge(term.ingredientId(), coefficient, (a, b) -> bounded(add(a, b), false));
        }
        if (totals.size() > INGREDIENTS) fail(EXACT_RESOURCE_LIMIT);
        if (!policies.keySet().equals(totals.keySet()) || !residuals.keySet().equals(totals.keySet())
                || !balances.keySet().equals(totals.keySet())) fail(UNIT_POLICY_UNAPPROVED);

        var output = new ArrayList<Line>();
        for (var entry : totals.entrySet()) {
            UUID id = entry.getKey(); Policy policy = policies.get(id);
            BigInteger d = policy.domain().commonDenominator();
            ExactQuantity before = residuals.get(id);
            if (before == null) fail(INVALID_RESIDUAL);
            BigInteger residual = before.coefficient(d), quantum = policy.quantum().coefficient(d);
            if (residual.abs().shiftLeft(1).compareTo(quantum) > 0) fail(INVALID_RESIDUAL);
            BigInteger posted = BigInteger.ZERO;
            if (entry.getValue().signum() > 0) {
                BigInteger total = bounded(add(entry.getValue(), residual), false);
                BigInteger[] qr = total.abs().divideAndRemainder(quantum);
                BigInteger k = qr[0].add(qr[1].shiftLeft(1).compareTo(quantum) >= 0 ? BigInteger.ONE : BigInteger.ZERO);
                posted = bounded(multiply(k.multiply(BigInteger.valueOf(total.signum())), quantum), false);
            }
            if (posted.signum() < 0) fail(INVALID_RESIDUAL);
            BigInteger after = bounded(add(add(entry.getValue(), residual), posted.negate()), false);
            BigDecimal postedDecimal = ledger(new ExactQuantity(posted, d), POSTED_QUANTITY_OVERFLOW);
            BigDecimal balanceBefore = balance(balances.get(id));
            BigDecimal balanceAfter = balance(balanceBefore.subtract(postedDecimal));
            output.add(new Line(id, policy.domain().stockUnit(), policy.revision(), policy.domain().revision(),
                    new ExactQuantity(entry.getValue(), d), before, new ExactQuantity(after, d),
                    postedDecimal, balanceBefore, balanceAfter));
        }
        return new Result(RULE, output);
    }

    private static BigDecimal decimal(BigDecimal value, int precision, int scale, boolean zeroAllowed) {
        if (value == null || value.signum() < 0 || (!zeroAllowed && value.signum() == 0)) fail(INVALID_QUANTITY);
        // Bound the exponent before setScale can allocate an enormous power of ten.
        if (value.scale() < -precision || (long) value.precision() - value.scale() > precision - scale)
            fail(EXACT_RESOURCE_LIMIT);
        try {
            var normalized = value.stripTrailingZeros();
            if (normalized.scale() > scale) fail(INVALID_QUANTITY);
            var result = normalized.setScale(scale, RoundingMode.UNNECESSARY);
            if (result.precision() > precision) fail(INVALID_QUANTITY);
            return result;
        } catch (ArithmeticException ex) { throw new QuantityFailure(INVALID_QUANTITY); }
    }

    private static BigDecimal ledger(ExactQuantity value, QuantityFailure.Code error) {
        BigInteger[] qr = value.numerator().multiply(THOUSAND).divideAndRemainder(value.denominator());
        if (qr[1].signum() != 0) fail(UNIT_POLICY_MISMATCH);
        var result = new BigDecimal(qr[0], 3);
        if (result.abs().compareTo(LEDGER_LIMIT) > 0) fail(error);
        return result;
    }
    private static BigDecimal balance(BigDecimal value) {
        if (value == null) fail(INVALID_QUANTITY);
        if (value.abs().compareTo(LEDGER_LIMIT) > 0) fail(BALANCE_OVERFLOW);
        if (value.stripTrailingZeros().scale() > 3) fail(INVALID_QUANTITY);
        return value.setScale(3, RoundingMode.UNNECESSARY);
    }
}
