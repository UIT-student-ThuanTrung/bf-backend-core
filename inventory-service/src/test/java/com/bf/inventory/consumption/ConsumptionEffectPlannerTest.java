package com.bf.inventory.consumption;

import java.math.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static com.bf.inventory.consumption.ConsumptionEffectPlanner.*;
import static com.bf.inventory.consumption.ConsumptionReceiveGuard.*;
import static com.bf.inventory.consumption.ConsumptionFailure.Code.*;
import static org.assertj.core.api.Assertions.*;

/** Detached plans over explicit fixtures, not SQL atomicity or a verified Recipe adapter. */
class ConsumptionEffectPlannerTest {
    static UUID id(long n) { return new UUID(0, n); }
    static BigDecimal n(String value) { return new BigDecimal(value); }
    static Rational q(String a, String b) { return new Rational(a, b); }
    final Scope scope = new Scope(id(1), id(2));
    final String referenceHash = "a".repeat(64), manifestHash = "b".repeat(64);
    Basis basis(long revision) {
        var event = new Event(new Stream(scope, "order-source", id(91)), 1, id(92), id(93), "c".repeat(64), Mode.KDS, Trigger.DONE, 1, 1);
        return new Basis(event, id(3), id(4), referenceHash, id(5), manifestHash, revision);
    }
    Policy policy(long ingredient) {
        return new Policy(id(ingredient), "g", "policy-v1", "domain-v1", q("1", "1000"), Set.of(BigInteger.valueOf(30000)), null);
    }
    Component component(long ingredient, String numerator, String denominator) {
        return new Component(id(ingredient), Kind.RAW, "g", q(numerator, denominator), Set.of(BigInteger.valueOf(30000)));
    }
    Resolved resolved(List<Component> components) { return new Resolved(id(4), referenceHash, scope, id(3), 1, components); }
    Manifest manifest(Map<UUID, Policy> policies) { return new Manifest(id(5), manifestHash, scope, policies); }
    Plan single(Component component, Prior prior, long revision) {
        return plan(basis(revision), resolved(List.of(component)), manifest(Map.of(component.ingredientId(), policy(31))), Map.of(component.ingredientId(), prior));
    }
    static Prior prior(Rational residual, BigDecimal balance, BigDecimal cost) {
        return new Prior("g", "policy-v1", "domain-v1", residual, balance, cost);
    }
    static void failure(ConsumptionFailure.Code code, Runnable run) {
        assertThatThrownBy(run::run).isInstanceOfSatisfying(ConsumptionFailure.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }
    @Test void thirdsMatchRecipeGoldenVectorAndConserveWithoutSqlWrites() {
        var first = single(component(31, "1", "3"), prior(Rational.zero(), n("1"), null), 0);
        var row = first.journals().getFirst();
        assertThat(row.postedQuantity()).isEqualByComparingTo(".333");
        assertThat(row.after()).isEqualTo(q("1", "3000"));
        assertThat(first.movements().getFirst().qtyChange()).isEqualByComparingTo("-.333");
        assertThat(first.basis()).isEqualTo(basis(0));
        assertThat(row.unitCost()).isNull();
        var second = single(component(31, "1", "3"), prior(row.after(), row.balanceAfter(), null), 1);
        var b = second.journals().getFirst();
        assertThat(b.postedQuantity()).isEqualByComparingTo(".334");
        assertThat(b.after()).isEqualTo(q("-1", "3000"));
        var third = single(component(31, "1", "3"), prior(b.after(), b.balanceAfter(), null), 2);
        assertThat(third.journals().getFirst().postedQuantity()).isEqualByComparingTo(".333");
        assertThat(third.journals().getFirst().after()).isEqualTo(Rational.zero());
        assertThat(third.journals().getFirst().balanceAfter()).isZero();
    }
    @Test void zeroPostKeepsJournalAndEffectRevisionIntentWithoutMovement() {
        var result = single(component(31, "1", "3000"), prior(Rational.zero(), n("0"), null), 7);
        assertThat(result.journals()).hasSize(1); assertThat(result.movements()).isEmpty();
        assertThat(result.journals().getFirst().after()).isEqualTo(q("1", "3000"));
        assertThat(result.nextEffectRevision()).isEqualTo(8);
    }
    @Test void zeroExactPreservesNegativeHalfResidualAndPositiveHalfRoundsUp() {
        var zero = single(component(31, "0", "1"), prior(q("-1", "2000"), n("0"), null), 0);
        assertThat(zero.journals().getFirst().after()).isEqualTo(q("-1", "2000"));
        assertThat(zero.movements()).isEmpty();
        var half = single(component(31, "1", "2000"), prior(Rational.zero(), n("0"), null), 0);
        assertThat(half.journals().getFirst().postedQuantity()).isEqualByComparingTo(".001");
        assertThat(half.journals().getFirst().balanceAfter()).isEqualByComparingTo("-.001");
        assertThat(half.journals().getFirst().after()).isEqualTo(q("-1", "2000"));
    }
    @Test void lateIngredientOverflowReturnsNoPartialPlanAndDoesNotMutateInput() {
        var values = List.of(component(31, "1", "1"), component(32, "1", "1"));
        var prior = new HashMap<>(Map.of(id(31), prior(Rational.zero(), n("10"), n("0")),
                id(32), prior(Rational.zero(), n("-999999999.999"), null)));
        var original = new HashMap<>(prior);
        failure(BALANCE_OVERFLOW, () -> plan(basis(1), resolved(values), manifest(Map.of(id(31), policy(31), id(32), policy(32))), prior));
        assertThat(prior).isEqualTo(original);
    }
    @Test void policiesAndPriorStatesMustCoverTheCompleteVectorExactly() {
        var vector = resolved(List.of(component(31, "1", "3")));
        failure(UNIT_POLICY_UNAPPROVED, () -> plan(basis(0), vector, manifest(Map.of()), Map.of(id(31), prior(Rational.zero(), n("0"), null))));
        failure(UNIT_POLICY_UNAPPROVED, () -> plan(basis(0), vector, manifest(Map.of(id(31), policy(31))), Map.of()));
        failure(INVALID_EVENT, () -> plan(basis(0), resolved(List.of()), manifest(Map.of()), Map.of()));
    }
    @Test void noDefaultQuantumOrUnsafeUnitOrUnknownFactorIsAccepted() {
        failure(UNIT_POLICY_UNAPPROVED, () -> new Policy(id(31), "g", "p", "d", q("1", "10000"), Set.of(BigInteger.valueOf(30000)), null));
        var notAdmitted = new Component(id(31), Kind.RAW, "g", q("1", "3"), Set.of(BigInteger.valueOf(60000)));
        failure(UNIT_POLICY_MISMATCH, () -> single(notAdmitted, prior(Rational.zero(), n("0"), null), 0));
        var unit = new Component(id(31), Kind.RAW, "kg", q("1", "3"), Set.of(BigInteger.valueOf(30000)));
        failure(UNIT_POLICY_MISMATCH, () -> single(unit, prior(Rational.zero(), n("0"), null), 0));
    }
    @Test void referenceManifestAndScopeMustMatchBeforePlanning() {
        var prior = Map.of(id(31), prior(Rational.zero(), n("0"), null));
        var m = manifest(Map.of(id(31), policy(31))); var r = resolved(List.of(component(31, "1", "3")));
        var bad = new Resolved(id(4), "c".repeat(64), scope, id(3), 1, r.components());
        failure(REFERENCE_DIGEST_MISMATCH, () -> plan(basis(0), bad, m, prior));
        var other = new Manifest(id(5), manifestHash, new Scope(id(1), id(99)), m.policies());
        failure(SOURCE_SCOPE_FORBIDDEN, () -> plan(basis(0), r, other, prior));
        var differentManifest = new Manifest(id(9), manifestHash, scope, m.policies());
        failure(UNIT_POLICY_MISMATCH, () -> plan(basis(0), r, differentManifest, prior));
    }
    @Test void btpIsNotExpandedOrPartiallyPostedAndPendingValuationIsPreserved() {
        var btp = new Component(id(31), Kind.SEMI_FINISHED, "g", q("1", "3"), Set.of(BigInteger.valueOf(30000)));
        failure(UNSUPPORTED_INGREDIENT_KIND, () -> single(btp, prior(Rational.zero(), n("0"), null), 0));
        var knownZero = single(component(31, "1", "1"), prior(Rational.zero(), n("0"), n("0")), 0);
        assertThat(knownZero.movements().getFirst().unitCost()).isEqualByComparingTo("0");
        var unknown = single(component(31, "1", "1"), prior(Rational.zero(), n("0"), null), 0);
        assertThat(unknown.movements().getFirst().unitCost()).isNull();
    }
    @Test void rejectsNonCanonicalRationalAndStoredResourceOverflow() {
        for (var pair : List.of(new String[]{"2", "6"}, new String[]{"01", "1"}, new String[]{"-0", "1"}, new String[]{"1", "-1"}, new String[]{"0", "3"}))
            failure(INVALID_RATIONAL, () -> q(pair[0], pair[1]));
        failure(EXACT_RESOURCE_LIMIT, () -> q("9".repeat(1025), "1"));
        failure(INVALID_RESIDUAL, () -> single(component(31, "1", "3"), prior(q("1", "1000"), n("0"), null), 0));
        failure(POSTED_QUANTITY_OVERFLOW, () -> single(component(31, "1000000000", "1"), prior(Rational.zero(), n("0"), null), 0));
        failure(REVISION_EXHAUSTED, () -> single(component(31, "1", "3"), prior(Rational.zero(), n("0"), null), Long.MAX_VALUE));
    }
    @Test void outputOrderIsStableAndCollectionsAreDefensivelyCopied() {
        var values = new ArrayList<>(List.of(component(32, "1", "3"), component(31, "1", "3")));
        var r = resolved(values); values.clear();
        var policies = new HashMap<>(Map.of(id(31), policy(31), id(32), policy(32))); var m = manifest(policies); policies.clear();
        var prior = Map.of(id(31), prior(Rational.zero(), n("0"), null), id(32), prior(Rational.zero(), n("0"), null));
        var result = plan(basis(0), r, m, prior);
        assertThat(result.journals()).extracting(JournalIntent::ingredientId).containsExactly(id(31), id(32));
        assertThatThrownBy(() -> result.journals().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.movements().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(result).isEqualTo(plan(basis(0), resolved(List.of(component(31, "1", "3"), component(32, "1", "3"))), m, prior));
    }
    @Test void existingResidualCannotSilentlyChangeUnitQuantumPolicyOrDomainRevision() {
        var r = resolved(List.of(component(31, "1", "3"))); var m = manifest(Map.of(id(31), policy(31)));
        for (var previous : List.of(
                new Prior("kg", "policy-v1", "domain-v1", Rational.zero(), n("0"), null),
                new Prior("g", "policy-v0", "domain-v1", Rational.zero(), n("0"), null),
                new Prior("g", "policy-v1", "domain-v0", Rational.zero(), n("0"), null))) {
            failure(UNIT_POLICY_MISMATCH, () -> plan(basis(0), r, m, Map.of(id(31), previous)));
        }
    }
}
