package com.bf.inventory.consumption;

import java.math.*;
import java.util.*;
import static com.bf.inventory.consumption.ConsumptionReceiveGuard.*;
import static com.bf.inventory.consumption.ConsumptionFailure.Code.*;

/** Inventory-side whole-effect arithmetic. Produces intents, never SQL effects or an APPLIED receipt. */
public final class ConsumptionEffectPlanner {
    public static final String RULE = "US18_INVENTORY_RATIONAL_QUANTUM_PLAN_V1";
    private static final BigInteger THOUSAND = BigInteger.valueOf(1000);
    private static final BigInteger STORED_LIMIT = BigInteger.TEN.pow(1024);
    private static final BigInteger SCRATCH_LIMIT = BigInteger.TEN.pow(2048);
    private static final BigDecimal LEDGER_LIMIT = new BigDecimal("999999999.999");
    private ConsumptionEffectPlanner() {}

    /** Canonical transport rational; bounds and syntax checked before BigInteger parsing. */
    public record Rational(String numerator, String denominator) {
        public Rational {
            BigInteger n = parse(numerator, true), d = parse(denominator, false);
            if (d.signum() <= 0 || !n.gcd(d).equals(BigInteger.ONE)) fail(INVALID_RATIONAL);
        }
        public static Rational zero() { return new Rational("0", "1"); }
        private BigInteger n() { return new BigInteger(numerator); }
        private BigInteger d() { return new BigInteger(denominator); }
    }
    public enum Kind { RAW, SEMI_FINISHED }
    public record Component(UUID ingredientId, Kind kind, String stockUnit, Rational exact, Set<BigInteger> conversionFactors) {
        public Component {
            required(ingredientId); required(kind); text(stockUnit); required(exact);
            if (exact.n().signum() < 0) fail(INVALID_RATIONAL);
            required(conversionFactors);
            if (conversionFactors.isEmpty()) fail(UNIT_POLICY_MISMATCH);
            if (conversionFactors.size() > 64) fail(EXACT_RESOURCE_LIMIT);
            for (var factor : conversionFactors) {
                required(factor); bound(factor, false);
                if (factor.signum() <= 0 || factor.compareTo(BigInteger.TEN.pow(12)) >= 0) fail(UNIT_POLICY_MISMATCH);
            }
            conversionFactors = Set.copyOf(conversionFactors);
        }
    }
    public record Policy(UUID ingredientId, String stockUnit, String policyRevision, String numericDomainRevision,
                         Rational quantum, Set<BigInteger> factors, BigInteger commonDenominator) {
        public Policy {
            required(ingredientId); text(stockUnit); text(policyRevision); text(numericDomainRevision);
            required(quantum); required(factors);
            if (factors.isEmpty()) fail(UNIT_POLICY_UNAPPROVED);
            if (factors.size() > 64) fail(EXACT_RESOURCE_LIMIT);
            var copy = new TreeSet<BigInteger>(); BigInteger lcm = BigInteger.ONE;
            for (var factor : factors) {
                required(factor); bound(factor, false);
                if (factor.signum() <= 0 || factor.compareTo(BigInteger.TEN.pow(12)) >= 0) fail(UNIT_POLICY_MISMATCH);
                copy.add(factor); lcm = bound(multiply(lcm.divide(lcm.gcd(factor)), factor), false);
            }
            BigInteger d = bound(multiply(lcm, THOUSAND), false);
            if (commonDenominator != null && !commonDenominator.equals(d)) fail(UNIT_POLICY_MISMATCH);
            commonDenominator = d; factors = Collections.unmodifiableSortedSet(copy);
            BigInteger[] scaled = quantum.n().multiply(THOUSAND).divideAndRemainder(quantum.d());
            if (quantum.n().signum() <= 0 || scaled[1].signum() != 0 || scaled[0].compareTo(new BigInteger("999999999999")) > 0)
                fail(UNIT_POLICY_UNAPPROVED);
            coefficient(quantum, d);
        }
    }
    public record Manifest(UUID id, String digest, Scope scope, Map<UUID, Policy> policies) {
        public Manifest {
            required(id); hash(digest); required(scope); required(policies);
            if (policies.size() > 128) fail(EXACT_RESOURCE_LIMIT);
            policies.forEach((idKey, policy) -> {
                required(policy); if (!policy.ingredientId().equals(idKey)) fail(UNIT_POLICY_MISMATCH);
            });
            policies = Map.copyOf(policies);
        }
    }
    public record Prior(String stockUnit, String policyRevision, String numericDomainRevision,
                        Rational residual, BigDecimal balance, BigDecimal unitCost) {
        public Prior {
            text(stockUnit); text(policyRevision); text(numericDomainRevision); required(residual);
            balance = ConsumptionEffectPlanner.balance(balance); unitCost = cost(unitCost);
        }
    }
    /** Must come from the future verified Recipe adapter, not a POS ingredient vector. */
    public record Resolved(UUID referenceSetId, String digest, Scope scope, UUID sendPartId,
                           int quantityDelta, List<Component> components) {
        public Resolved {
            required(referenceSetId); hash(digest); required(scope); required(sendPartId); required(components);
            if (quantityDelta < 1) fail(INVALID_EVENT);
            if (components.size() > 128) fail(EXACT_RESOURCE_LIMIT);
            components.forEach(ConsumptionReceiveGuard::required); components = List.copyOf(components);
        }
    }
    public record Basis(Event event, UUID sendPartId, UUID referenceSetId, String referenceDigest,
                        UUID policyManifestId, String policyManifestDigest,
                        long currentEffectRevision) {
        public Basis {
            required(event); required(sendPartId); required(referenceSetId); hash(referenceDigest);
            required(policyManifestId); hash(policyManifestDigest);
            if (currentEffectRevision < 0) fail(INVALID_EVENT);
        }
        public Scope scope() { return event.stream().scope(); }
        public int quantityDelta() { return event.quantityDelta(); }
    }
    public record JournalIntent(UUID ingredientId, String stockUnit, String policyRevision, String numericDomainRevision,
                                Rational exact, Rational before, Rational after, BigDecimal postedQuantity,
                                BigDecimal balanceAfter, BigDecimal unitCost) {}
    /** Zero-post journal has no corresponding movement; null unitCost remains PENDING. */
    public record MovementIntent(UUID ingredientId, BigDecimal qtyChange, BigDecimal balanceAfter, BigDecimal unitCost) {}
    public record Plan(String calculationRule, Basis basis, long nextEffectRevision,
                       List<JournalIntent> journals, List<MovementIntent> movements) {
        public Plan { required(basis); journals = List.copyOf(journals); movements = List.copyOf(movements); }
    }

    public static Plan plan(Basis basis, Resolved resolved, Manifest manifest, Map<UUID, Prior> priorState) {
        required(basis); required(resolved); required(manifest); required(priorState);
        if (!basis.scope().equals(resolved.scope()) || !basis.scope().equals(manifest.scope())) fail(SOURCE_SCOPE_FORBIDDEN);
        if (!basis.referenceSetId().equals(resolved.referenceSetId()) || !basis.referenceDigest().equals(resolved.digest())
                || !basis.sendPartId().equals(resolved.sendPartId()) || basis.quantityDelta() != resolved.quantityDelta()) fail(REFERENCE_DIGEST_MISMATCH);
        if (!basis.policyManifestId().equals(manifest.id()) || !basis.policyManifestDigest().equals(manifest.digest())) fail(UNIT_POLICY_MISMATCH);
        if (priorState.size() > 128) fail(EXACT_RESOURCE_LIMIT);
        priorState.forEach((id, state) -> { required(id); required(state); }); priorState = Map.copyOf(priorState);
        var components = new TreeMap<UUID, Component>(Comparator.comparing(UUID::toString));
        for (var component : resolved.components()) {
            if (components.putIfAbsent(component.ingredientId(), component) != null) fail(INVALID_EVENT);
        }
        if (components.isEmpty()) fail(INVALID_EVENT); // missing vector is not a zero-consumption effect.
        if (!components.keySet().equals(manifest.policies().keySet()) || !components.keySet().equals(priorState.keySet()))
            fail(UNIT_POLICY_UNAPPROVED);
        if (basis.currentEffectRevision() == Long.MAX_VALUE) fail(REVISION_EXHAUSTED);
        var journals = new ArrayList<JournalIntent>(); var movements = new ArrayList<MovementIntent>();
        for (var component : components.values()) {
            if (component.kind() != Kind.RAW) fail(UNSUPPORTED_INGREDIENT_KIND);
            var policy = manifest.policies().get(component.ingredientId()); var prior = priorState.get(component.ingredientId());
            if (!component.stockUnit().equals(policy.stockUnit())) fail(UNIT_POLICY_MISMATCH);
            if (!prior.stockUnit().equals(policy.stockUnit()) || !prior.policyRevision().equals(policy.policyRevision())
                    || !prior.numericDomainRevision().equals(policy.numericDomainRevision())) fail(UNIT_POLICY_MISMATCH);
            if (!policy.factors().containsAll(component.conversionFactors())) fail(UNIT_POLICY_MISMATCH);
            BigInteger d = policy.commonDenominator(), q = coefficient(policy.quantum(), d);
            BigInteger exact = coefficient(component.exact(), d), before = coefficient(prior.residual(), d);
            if (before.abs().shiftLeft(1).compareTo(q) > 0) fail(INVALID_RESIDUAL);
            BigInteger total = bound(exact.add(before), false), posted = BigInteger.ZERO;
            if (exact.signum() > 0) {
                var qr = total.abs().divideAndRemainder(q);
                BigInteger k = qr[0].add(qr[1].shiftLeft(1).compareTo(q) >= 0 ? BigInteger.ONE : BigInteger.ZERO);
                posted = bound(multiply(k.multiply(BigInteger.valueOf(total.signum())), q), false);
            }
            if (posted.signum() < 0) fail(INVALID_RESIDUAL);
            BigInteger[] postedScale = posted.multiply(THOUSAND).divideAndRemainder(d);
            if (postedScale[1].signum() != 0) fail(UNIT_POLICY_MISMATCH);
            var quantity = new BigDecimal(postedScale[0], 3);
            if (quantity.compareTo(LEDGER_LIMIT) > 0) fail(POSTED_QUANTITY_OVERFLOW);
            var afterBalance = balance(prior.balance().subtract(quantity));
            var after = rational(total.subtract(posted), d);
            journals.add(new JournalIntent(component.ingredientId(), policy.stockUnit(), policy.policyRevision(), policy.numericDomainRevision(),
                    component.exact(), prior.residual(), after, quantity, afterBalance, prior.unitCost()));
            if (quantity.signum() > 0) movements.add(new MovementIntent(component.ingredientId(), quantity.negate(), afterBalance, prior.unitCost()));
        }
        return new Plan(RULE, basis, basis.currentEffectRevision() + 1, journals, movements);
    }

    private static Rational rational(BigInteger n, BigInteger d) {
        var gcd = n.gcd(d); return new Rational(bound(n.divide(gcd), false).toString(), bound(d.divide(gcd), false).toString());
    }
    private static BigInteger coefficient(Rational value, BigInteger denominator) {
        if (denominator.remainder(value.d()).signum() != 0) fail(UNIT_POLICY_MISMATCH);
        return bound(multiply(value.n(), denominator.divide(value.d())), false);
    }
    private static BigInteger parse(String value, boolean signed) {
        if (value == null || value.isEmpty()) fail(INVALID_RATIONAL);
        int start = signed && value.charAt(0) == '-' ? 1 : 0, length = value.length() - start;
        if (length > 1024) fail(EXACT_RESOURCE_LIMIT);
        if (length == 0 || length > 1 && value.charAt(start) == '0' || value.equals("-0")) fail(INVALID_RATIONAL);
        for (int i = start; i < value.length(); i++) if (value.charAt(i) < '0' || value.charAt(i) > '9') fail(INVALID_RATIONAL);
        return new BigInteger(value);
    }
    private static BigInteger bound(BigInteger value, boolean scratch) {
        var limit = scratch ? SCRATCH_LIMIT : STORED_LIMIT;
        if (value.abs().bitLength() > limit.bitLength() || value.abs().compareTo(limit) >= 0) fail(EXACT_RESOURCE_LIMIT);
        return value;
    }
    private static BigInteger multiply(BigInteger a, BigInteger b) {
        if ((long) a.abs().bitLength() + b.abs().bitLength() > SCRATCH_LIMIT.bitLength()) fail(EXACT_RESOURCE_LIMIT);
        return bound(a.multiply(b), true);
    }
    private static BigDecimal balance(BigDecimal value) {
        if (value == null) fail(INVALID_EVENT);
        if (value.abs().compareTo(LEDGER_LIMIT) > 0) fail(BALANCE_OVERFLOW);
        if (value.stripTrailingZeros().scale() > 3) fail(INVALID_EVENT);
        return value.setScale(3, RoundingMode.UNNECESSARY);
    }
    private static BigDecimal cost(BigDecimal value) {
        if (value == null) return null;
        if (value.signum() < 0 || value.compareTo(new BigDecimal("999999999999.99")) > 0
                || value.stripTrailingZeros().scale() > 2) fail(INVALID_EVENT);
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }
}
