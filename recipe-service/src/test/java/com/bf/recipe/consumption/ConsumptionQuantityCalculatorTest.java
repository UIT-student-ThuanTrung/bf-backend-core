package com.bf.recipe.consumption;

import java.math.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.bf.recipe.consumption.ConsumptionQuantityCalculator.*;
import static com.bf.recipe.consumption.QuantityFailure.Code.*;

class ConsumptionQuantityCalculatorTest {
    static BigDecimal n(String value) { return new BigDecimal(value); }
    static UUID id(long value) { return new UUID(0, value); }
    static ExactQuantity q(long n, long d) { return new ExactQuantity(BigInteger.valueOf(n), BigInteger.valueOf(d)); }
    static void failure(QuantityFailure.Code code, Runnable run) {
        assertThatThrownBy(run::run).isInstanceOfSatisfying(QuantityFailure.class, ex -> assertThat(ex.code()).isEqualTo(code));
    }
    static Term term(long term, long ingredient, String unit, String amount, String waste, String factor) {
        return new Term(id(term), id(ingredient), IngredientKind.RAW, unit, n(amount), n(waste), n(factor));
    }
    static Policy policy(long ingredient, String unit, ExactQuantity quantum, long... factors) {
        var set = new HashSet<BigInteger>(); for (long factor : factors) set.add(BigInteger.valueOf(factor));
        return new Policy(NumericDomain.create(id(ingredient), unit, "domain-v1", set), "policy-v1", quantum);
    }
    static Line single(int delta, Term term, Policy policy, ExactQuantity residual, String balance) {
        return calculate(delta, List.of(term), Map.of(term.ingredientId(), policy), Map.of(term.ingredientId(), residual),
                Map.of(term.ingredientId(), n(balance))).lines().getFirst();
    }

    @Test void appliesQuantityWasteAndDivisionInCorrectDirection() {
        var result = single(2, term(1, 1, "kg", "10", "25", "1000"), policy(1, "kg", q(1, 1000), 10000000), ExactQuantity.ZERO, "1");
        assertThat(result.exact()).isEqualTo(q(1, 40));
        assertThat(result.postedQuantity()).isEqualByComparingTo(".025");
        assertThat(result.balanceAfter()).isEqualByComparingTo(".975");
        assertThat(result.residualAfter()).isEqualTo(ExactQuantity.ZERO);
    }
    @Test void repeatedThirdsConserveAndRetrySameInputDoesNotMutatePriorState() {
        var term = term(1, 1, "g", "1", "0", "3"); var policy = policy(1, "g", q(1, 1000), 30000);
        var first = single(1, term, policy, ExactQuantity.ZERO, "0");
        assertThat(single(1, term, policy, ExactQuantity.ZERO, "0")).isEqualTo(first);
        var second = single(1, term, policy, first.residualAfter(), first.balanceAfter().toPlainString());
        var third = single(1, term, policy, second.residualAfter(), second.balanceAfter().toPlainString());
        assertThat(first.postedQuantity()).isEqualByComparingTo(".333");
        assertThat(second.postedQuantity()).isEqualByComparingTo(".334");
        assertThat(third.postedQuantity()).isEqualByComparingTo(".333");
        assertThat(third.residualAfter()).isEqualTo(ExactQuantity.ZERO);
        assertThat(third.balanceAfter()).isEqualByComparingTo("-1");
    }
    @Test void positiveHalfUpAndNegativeHalfResidualDoNotCreateNegativePost() {
        var p = policy(1, "g", q(1, 1000), 20000);
        var half = single(1, term(1, 1, "g", ".001", "0", "2"), p, ExactQuantity.ZERO, "1");
        assertThat(half.postedQuantity()).isEqualByComparingTo(".001");
        assertThat(half.residualAfter()).isEqualTo(q(-1, 2000));
        var zero = single(1, term(1, 1, "g", "0", "0", "2"), p, half.residualAfter(), "1");
        assertThat(zero.postedQuantity()).isZero();
        assertThat(zero.residualAfter()).isEqualTo(q(-1, 2000));
        var positive = single(1, term(1, 1, "g", ".001", "0", "2"), p, half.residualAfter(), "1");
        assertThat(positive.postedQuantity()).isZero();
        assertThat(positive.residualAfter()).isEqualTo(ExactQuantity.ZERO);
    }
    @Test void explicitQuantumIsNotInferredFromUnitFamilyOrLabel() {
        var t = term(1, 1, "piece", ".5", "0", "1");
        var discrete = single(1, t, policy(1, "piece", q(1, 1), 10000), ExactQuantity.ZERO, "10");
        var fractional = single(1, t, policy(1, "piece", q(1, 1000), 10000), ExactQuantity.ZERO, "10");
        assertThat(discrete.postedQuantity()).isEqualByComparingTo("1");
        assertThat(discrete.residualAfter()).isEqualTo(q(-1, 2));
        assertThat(fractional.postedQuantity()).isEqualByComparingTo(".5");
        failure(UNIT_POLICY_MISMATCH, () -> policy(1, "g", q(1, 10000), 10000));
        failure(UNIT_POLICY_UNAPPROVED, () -> policy(1, "g", ExactQuantity.ZERO, 10000));
    }
    @Test void baseAndToppingQuantitiesAreAddedBeforeOneIngredientRounding() {
        var a = term(1, 1, "g", ".001", "0", "3"); var b = term(2, 1, "g", ".001", "0", "3");
        var policies = Map.of(id(1), policy(1, "g", q(1, 1000), 30000));
        var result = calculate(1, List.of(a, b), policies, Map.of(id(1), ExactQuantity.ZERO), Map.of(id(1), n("1")));
        assertThat(result.lines()).hasSize(1);
        assertThat(result.lines().getFirst().exact()).isEqualTo(q(1, 1500));
        assertThat(result.lines().getFirst().postedQuantity()).isEqualByComparingTo(".001");
        assertThat(result).isEqualTo(calculate(1, List.of(b, a), policies, Map.of(id(1), ExactQuantity.ZERO), Map.of(id(1), n("1"))));
        assertThatThrownBy(() -> result.lines().clear()).isInstanceOf(UnsupportedOperationException.class);
    }
    @Test void zeroPostRemainsInOutputAndNegativeInventoryIsAllowed() {
        var result = single(1, term(1, 1, "g", ".001", "0", "3"), policy(1, "g", q(1, 1000), 30000), ExactQuantity.ZERO, "0");
        assertThat(result.postedQuantity()).isZero();
        assertThat(result.residualAfter()).isEqualTo(q(1, 3000));
        assertThat(single(3, term(1, 1, "g", "1", "0", "1"), policy(1, "g", q(1, 1000), 10000), ExactQuantity.ZERO, "0").balanceAfter())
                .isEqualByComparingTo("-3");
    }
    @Test void rejectsMissingPriorResidualOrPolicyRatherThanAssumingZero() {
        var t = term(1, 1, "g", "1", "0", "1"); var p = policy(1, "g", q(1, 1000), 10000);
        failure(UNIT_POLICY_UNAPPROVED, () -> calculate(1, List.of(t), Map.of(), Map.of(id(1), ExactQuantity.ZERO), Map.of(id(1), n("1"))));
        failure(UNIT_POLICY_UNAPPROVED, () -> calculate(1, List.of(t), Map.of(id(1), p), Map.of(), Map.of(id(1), n("1"))));
        failure(UNIT_POLICY_UNAPPROVED, () -> calculate(1, List.of(t), Map.of(id(1), p), Map.of(id(1), ExactQuantity.ZERO), Map.of()));
    }
    @Test void rejectsUnknownFactorUnitScopeAndInvalidResidualWithoutClamping() {
        var t = term(1, 1, "g", "1", "0", "3");
        failure(UNIT_POLICY_MISMATCH, () -> single(1, t, policy(1, "g", q(1, 1000), 10000), ExactQuantity.ZERO, "1"));
        failure(UNIT_POLICY_MISMATCH, () -> single(1, t, policy(2, "g", q(1, 1000), 30000), ExactQuantity.ZERO, "1"));
        failure(UNIT_POLICY_MISMATCH, () -> single(1, t, policy(1, "kg", q(1, 1000), 30000), ExactQuantity.ZERO, "1"));
        failure(INVALID_RESIDUAL, () -> single(1, t, policy(1, "g", q(1, 1000), 30000), q(1, 1000), "1"));
        failure(UNIT_POLICY_MISMATCH, () -> single(1, t, policy(1, "g", q(1, 1000), 30000), q(1, 7), "1"));
    }
    @Test void refusesUnsupportedKindAndDuplicateTermsForWholeEffect() {
        var t = term(1, 1, "g", "1", "0", "1"); var p = Map.of(id(1), policy(1, "g", q(1, 1000), 10000));
        failure(DUPLICATE_TERM, () -> calculate(1, List.of(t, t), p, Map.of(id(1), ExactQuantity.ZERO), Map.of(id(1), n("1"))));
        var btp = new Term(id(1), id(1), IngredientKind.SEMI_FINISHED, "g", n("1"), n("0"), n("1"));
        failure(UNSUPPORTED_INGREDIENT_KIND, () -> single(1, btp, p.get(id(1)), ExactQuantity.ZERO, "1"));
    }
    @Test void checksBalanceAndPostedBoundsAtBoundaryWithoutLosingExactInput() {
        var t = term(1, 1, "g", "999999999.999", "0", "1"); var p = policy(1, "g", q(1, 1000), 10000);
        assertThat(single(1, t, p, ExactQuantity.ZERO, "999999999.999").balanceAfter()).isZero();
        failure(POSTED_QUANTITY_OVERFLOW, () -> single(2, t, p, ExactQuantity.ZERO, "0"));
        failure(BALANCE_OVERFLOW, () -> single(1, t, p, ExactQuantity.ZERO, "-.001"));
        failure(BALANCE_OVERFLOW, () -> single(1, t, p, ExactQuantity.ZERO, "1000000000"));
    }
    @Test void rejectsInvalidScaleRangeQuantityAndExtremeExponents() {
        for (String value : List.of("-1", ".0001")) failure(INVALID_QUANTITY, () -> term(1, 1, "g", value, "0", "1"));
        failure(INVALID_QUANTITY, () -> term(1, 1, "g", "1", "100.01", "1"));
        failure(INVALID_QUANTITY, () -> term(1, 1, "g", "1", "0", "0"));
        failure(INVALID_QUANTITY, () -> term(1, 1, "g", "1", "0", ".00001"));
        failure(EXACT_RESOURCE_LIMIT, () -> term(1, 1, "g", "1E+100000000", "0", "1"));
        failure(INVALID_QUANTITY, () -> term(1, 1, "g", "1E-100000000", "0", "1"));
        failure(INVALID_QUANTITY, () -> calculate(0, List.of(), Map.of(), Map.of(), Map.of()));
        assertThat(term(1, 1, "g", "1.000000", "0.000", "1.00000").effectiveQuantity()).isEqualTo(n("1.000"));
    }
    @Test void enforcesTermAndIngredientCapsWithoutReturningPartialResult() {
        var terms = new ArrayList<Term>(); var policies = new HashMap<UUID, Policy>();
        var residuals = new HashMap<UUID, ExactQuantity>(); var balances = new HashMap<UUID, BigDecimal>();
        for (int i = 1; i <= 128; i++) {
            terms.add(term(i, i, "g", ".001", "0", "1"));
            policies.put(id(i), policy(i, "g", q(1, 1000), 10000)); residuals.put(id(i), ExactQuantity.ZERO); balances.put(id(i), n("1"));
        }
        assertThat(calculate(1, terms, policies, residuals, balances).lines()).hasSize(128);
        for (int i = 129; i <= 256; i++) terms.add(term(i, i - 128, "g", ".001", "0", "1"));
        assertThat(calculate(1, terms, policies, residuals, balances).lines()).hasSize(128)
                .allSatisfy(line -> assertThat(line.postedQuantity()).isEqualByComparingTo(".002"));
        policies.put(id(129), policy(129, "g", q(1, 1000), 10000));
        failure(EXACT_RESOURCE_LIMIT, () -> calculate(1, terms, policies, residuals, balances));
        var tooMany = new ArrayList<Term>(); for (int i = 1; i <= 257; i++) tooMany.add(term(i, 1, "g", "1", "0", "1"));
        failure(EXACT_RESOURCE_LIMIT, () -> calculate(1, tooMany, Map.of(), Map.of(), Map.of()));
    }
    @Test void failureOnLastIngredientDoesNotMutatePriorStateOrExposePartialOutput() {
        var residuals = new HashMap<UUID, ExactQuantity>(Map.of(id(1), ExactQuantity.ZERO, id(2), ExactQuantity.ZERO));
        var balances = new HashMap<UUID, BigDecimal>(Map.of(id(1), n("10"), id(2), n("-999999999.999")));
        var original = new HashMap<>(balances);
        var terms = List.of(term(1, 1, "g", "1", "0", "1"), term(2, 2, "g", "1", "0", "1"));
        var policies = Map.of(id(1), policy(1, "g", q(1, 1000), 10000), id(2), policy(2, "g", q(1, 1000), 10000));
        failure(BALANCE_OVERFLOW, () -> calculate(1, terms, policies, residuals, balances));
        assertThat(balances).isEqualTo(original);
        assertThat(residuals.values()).containsOnly(ExactQuantity.ZERO);
    }
}
