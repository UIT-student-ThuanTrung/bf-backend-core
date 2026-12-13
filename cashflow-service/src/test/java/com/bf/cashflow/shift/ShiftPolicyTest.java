package com.bf.cashflow.shift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

class ShiftPolicyTest {
    private final ShiftPolicy policy = new ShiftPolicy(UUID.randomUUID(), true, BigDecimal.TEN);

    private ShiftPolicy.Reconciliation count(long actual) {
        return policy.reconcile(
                BigDecimal.valueOf(100),
                BigDecimal.valueOf(50),
                BigDecimal.valueOf(30),
                BigDecimal.valueOf(actual));
    }

    @Test
    void exactBoundaryOnBothSidesDoesNotRequireApproval() {
        assertEquals(BigDecimal.valueOf(120), count(110).expected());
        assertEquals(BigDecimal.TEN.negate(), count(110).variance());
        assertFalse(count(110).reviewRequired());
        assertFalse(count(130).reviewRequired());
    }

    @Test
    void excessAndShortageOutsideThresholdRequireReview() {
        assertTrue(count(109).reviewRequired());
        assertTrue(count(131).reviewRequired());
    }

    @Test
    void zeroThresholdIsExplicitNotAnImplicitFallback() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ShiftPolicy(UUID.randomUUID(), false, null));
        var zero = new ShiftPolicy(UUID.randomUUID(), false, BigDecimal.ZERO);
        assertFalse(
                zero.reconcile(BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ONE)
                        .reviewRequired());
        assertTrue(
                zero.reconcile(BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO)
                        .reviewRequired());
    }

    @Test
    void rejectFractionalOrNegativeCashWithoutRounding() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ShiftPolicy(UUID.randomUUID(), false, new BigDecimal("0.01")));
        assertThrows(IllegalArgumentException.class, () -> count(-1));
    }

    @Test
    void totalsDoNotLosePrecisionOrClampNegativeExpected() {
        var large = new BigDecimal("9007199254740993");
        var result = policy.reconcile(BigDecimal.ZERO, BigDecimal.ONE, large, BigDecimal.ONE);
        assertEquals(large, result.variance());
        assertEquals(BigDecimal.ONE.subtract(large), result.expected());
    }

    @Test
    void onBehalfCloserCannotApproveEvenWithOwnerRole() {
        var closer = UUID.randomUUID();
        for (String role : new String[] {"OWNER", "MANAGER"}) {
            assertTrue(ShiftPolicy.canConfigure(role));
            assertFalse(ShiftPolicy.independentApprover(closer, closer, role));
            assertTrue(ShiftPolicy.independentApprover(closer, UUID.randomUUID(), role));
        }
    }

    @Test
    void invalidIdentitiesAndUnauthorizedRolesFailClosed() {
        assertFalse(ShiftPolicy.canConfigure("CASHIER"));
        assertFalse(ShiftPolicy.canConfigure(null));
        assertFalse(
                ShiftPolicy.independentApprover(UUID.randomUUID(), UUID.randomUUID(), "CASHIER"));
        assertFalse(ShiftPolicy.independentApprover(null, UUID.randomUUID(), "MANAGER"));
        assertFalse(ShiftPolicy.independentApprover(UUID.randomUUID(), null, "OWNER"));
    }
}
