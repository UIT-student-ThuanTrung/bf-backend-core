package com.bf.auth.service;

import com.bf.common.multitenancy.TenantContextHolder;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class ShiftApprovalPinService {
    private final ReceiptApprovalService attempts;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;

    public ShiftApprovalPinService(
            ReceiptApprovalService attempts, JdbcTemplate jdbc, PasswordEncoder encoder) {
        this.attempts = attempts;
        this.jdbc = jdbc;
        this.encoder = encoder;
    }

    public enum Decision {
        DEVICE_SWITCH_VERIFIED,
        ITEM_CHANGE_VERIFIED,
        DISCOUNT_VERIFIED,
        REFUND_VERIFIED,
        VARIANCE_VERIFIED,
        FORCE_CLOSE_VERIFIED,
        DENIED,
        LOCKED
    }

    // Only the authenticated closer may confirm a close on behalf of another cashier.
    @Transactional
    public Decision verifyForceClose(UUID authenticatedCloser, String pin, String reason) {
        if (reason == null || reason.isBlank()) {
            return Decision.DENIED;
        }
        return registeredPin(authenticatedCloser, pin, Decision.FORCE_CLOSE_VERIFIED);
    }

    // Cashflow supplies the stored closer. No portable approval is issued.
    @Transactional
    public Decision verifyVariance(UUID actor, UUID closer, String pin) {
        if (closer == null || closer.equals(actor)) {
            return Decision.DENIED;
        }
        return registeredPin(actor, pin, Decision.VARIANCE_VERIFIED);
    }

    // Only the PIN decision crosses this boundary. Order owns the one-time request.
    @Transactional
    public Decision verifyItemChange(UUID approver, UUID requester, String pin) {
        if (requester == null || requester.equals(approver)) {
            return Decision.DENIED;
        }
        return registeredPin(approver, pin, Decision.ITEM_CHANGE_VERIFIED);
    }

    @Transactional
    public Decision verifyDiscount(UUID approver, UUID requester, String requesterRole, String pin) {
        if (requester == null || requester.equals(approver)
                || (!"CASHIER".equals(requesterRole) && !"MANAGER".equals(requesterRole))) {
            return Decision.DENIED;
        }
        return registeredPin(approver, pin, Decision.DISCOUNT_VERIFIED, "MANAGER".equals(requesterRole));
    }

    @Transactional
    public Decision verifyRefund(UUID approver, UUID requester, String requesterRole, String pin) {
        if (!"MANAGER".equals(requesterRole) || requester == null || requester.equals(approver)) {
            return Decision.DENIED;
        }
        return registeredPin(approver, pin, Decision.REFUND_VERIFIED, true);
    }

    public record DiscountApprover(UUID approverId, String displayName) {}

    @Transactional(readOnly = true)
    public List<DiscountApprover> discountApprovers(UUID requester, String requesterRole) {
        if (requester == null || (!"CASHIER".equals(requesterRole) && !"MANAGER".equals(requesterRole))) {
            return List.of();
        }
        return eligible(requester, "MANAGER".equals(requesterRole));
    }

    @Transactional(readOnly = true)
    public List<DiscountApprover> deviceApprovers() {
        return eligible(null, false);
    }

    @Transactional
    public Decision verifyDeviceSwitch(UUID approver, String pin) {
        return registeredPin(approver, pin, Decision.DEVICE_SWITCH_VERIFIED);
    }

    private List<DiscountApprover> eligible(UUID excluded, boolean ownerOnly) {
        attempts.scope();
        UUID tenant = TenantContextHolder.requireTenantId();
        UUID branch = TenantContextHolder.requireBranchId();
        return jdbc.query(
                """
                select u.id,u.full_name from receipt_approver_pins p
                join users u on u.id=p.user_id and u.status='ACTIVE'
                join tenants t on t.id=p.tenant_id and t.status='ACTIVE'
                join branches b on b.tenant_id=t.id and b.id=? and b.status='ACTIVE'
                where p.tenant_id=? and u.id is distinct from ?::uuid and
                  ((u.role_code='OWNER' and t.owner_id=u.id) or
                   (not ? and u.role_code='MANAGER' and u.tenant_id=t.id and u.branch_id=b.id))
                order by lower(u.full_name),u.id
                limit 100
                """,
                (row, index) -> new DiscountApprover(row.getObject(1, UUID.class), row.getString(2)),
                branch, tenant, excluded, ownerOnly);
    }

    private Decision registeredPin(UUID actor, String pin, Decision success) {
        return registeredPin(actor, pin, success, false);
    }

    private Decision registeredPin(UUID actor, String pin, Decision success, boolean ownerOnly) {
        if (actor == null || pin == null || !pin.matches("[0-9]{4}")) {
            return Decision.DENIED;
        }
        attempts.scope();
        UUID tenant = TenantContextHolder.requireTenantId();
        UUID branch = TenantContextHolder.requireBranchId();
        if (attempts.lockApprover(tenant, actor)) {
            return Decision.LOCKED;
        }
        var hashes =
                jdbc.query(
                        """
                        select p.pin_hash from receipt_approver_pins p
                        join users u on u.id=p.user_id and u.status='ACTIVE'
                        join tenants t on t.id=p.tenant_id and t.status='ACTIVE'
                        join branches b on b.tenant_id=t.id and b.id=? and b.status='ACTIVE'
                        where p.tenant_id=? and p.user_id=? and (NOT ? OR u.role_code='OWNER') and
                        ((u.role_code='OWNER' and t.owner_id=u.id) or
                         (u.role_code='MANAGER' and u.tenant_id=t.id and u.branch_id=b.id))
                        for share of u,t,b,p
                        """,
                        (rs, n) -> rs.getString(1),
                        branch,
                        tenant,
                        actor,
                        ownerOnly);
        if (hashes.size() != 1) {
            return Decision.DENIED;
        }
        if (!encoder.matches(pin, hashes.getFirst())) {
            boolean locked = attempts.recordFailure(tenant, actor);
            if (locked && (success == Decision.DISCOUNT_VERIFIED || success == Decision.REFUND_VERIFIED
                    || success == Decision.DEVICE_SWITCH_VERIFIED)) {
                return Decision.LOCKED;
            }
            return Decision.DENIED;
        }
        attempts.clearFailures(tenant, actor);
        return success;
    }
}
