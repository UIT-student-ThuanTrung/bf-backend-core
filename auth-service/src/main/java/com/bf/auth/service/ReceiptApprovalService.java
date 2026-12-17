package com.bf.auth.service;

import com.bf.auth.dto.response.ReceiptApproverPage;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.exception.ReceiptApprovalUnavailableException;
import com.bf.auth.repository.ReceiptApproverRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.common.exception.BadRequestException;
import com.bf.common.multitenancy.TenantContextHolder;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.extern.slf4j.Slf4j;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
@Transactional
public class ReceiptApprovalService {
    @Schema(name = "ReceiptApprovalRequest")
    public record Request(
            @NotNull UUID approverId,
            @NotBlank @Pattern(regexp = "[0-9]{4}") String pin,
            @NotNull UUID targetId,
            @Pattern(regexp = "RECEIPT_PRICE_VARIANCE|RECEIPT_ADJUST") @NotNull String actionType,
            @NotBlank @Pattern(regexp = "[a-f0-9]{64}") String fingerprint,
            @NotBlank @Size(max = 500) String reason) {
        @Override
        public String toString() {
            return "ReceiptApprovalRequest[PIN REDACTED]";
        }
    }

    public record Approval(
            UUID requestId,
            UUID tenantId,
            UUID branchId,
            String actionType,
            UUID targetId,
            String fingerprint,
            UUID requestedBy,
            UUID approvedBy,
            Instant expiresAt) {}

    public record Result(int status, String message, Approval approval) {}

    public record PinEnrollment(
            @NotBlank @Size(max = 128) String currentCredential,
            @NotNull @Pattern(regexp = "[0-9]{4}") String newPin) {
        @Override
        public String toString() {
            return "PinEnrollment[CREDENTIALS REDACTED]";
        }
    }

    private final UserRepository users;
    private final ReceiptApproverRepository approvers;
    private final PasswordEncoder encoder;
    private final JdbcTemplate jdbc;

    public ReceiptApprovalService(
            UserRepository users,
            PasswordEncoder encoder,
            JdbcTemplate jdbc,
            ReceiptApproverRepository approvers) {
        this.approvers = approvers;
        this.users = users;
        this.encoder = encoder;
        this.jdbc = jdbc;
    }

    void scope() {
        boolean bypassesIsolation =
                Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "select rolsuper or rolbypassrls from pg_roles where"
                                        + " rolname=current_user",
                                Boolean.class));
        if (bypassesIsolation) {
            throw new ReceiptApprovalUnavailableException();
        }
        jdbc.queryForObject(
                "select set_config('app.tenant_id',?,true)",
                String.class,
                TenantContextHolder.requireTenantId().toString());
        jdbc.queryForObject(
                "select set_config('app.branch_id',?,true)",
                String.class,
                TenantContextHolder.requireBranchId().toString());
    }

    @Transactional(readOnly = true)
    public ReceiptApproverPage approvers(int page, int size) {
        if (TenantContextHolder.getTenantId() == null
                || TenantContextHolder.getBranchId() == null) {
            throw new AccessDeniedException("Verified tenant and branch required");
        }
        if (page < 0 || size < 1 || size > 100) {
            throw new BadRequestException("Page must be non-negative and size between 1 and 100");
        }
        scope();
        // Match current approval authority: active tenant OWNER/MANAGER, including another
        // branch where the existing POST already permits it. This read never issues a grant.
        return approvers.findEligible(TenantContextHolder.requireTenantId(), page, size);
    }

    public Result approve(UUID requester, Request request) {
        scope();
        UUID tenant = TenantContextHolder.requireTenantId();
        UUID branch = TenantContextHolder.requireBranchId();
        if (lockApprover(tenant, request.approverId())) {
            return new Result(
                    429, "Approval locked for five minutes after three failed PIN attempts", null);
        }

        var manager = users.findById(request.approverId());
        var pinHashes =
                jdbc.query(
                        "select pin_hash from receipt_approver_pins where tenant_id=? and"
                                + " user_id=?",
                        (row, rowNumber) -> row.getString(1),
                        tenant,
                        request.approverId());
        String pinHash =
                pinHashes.isEmpty()
                        ? manager.map(user -> user.getPasswordHash()).orElse(null)
                        : pinHashes.getFirst();
        boolean valid =
                manager.isPresent()
                        && tenant.equals(manager.get().getTenantId())
                        && manager.get().getStatus() == UserStatus.ACTIVE
                        && Set.of("OWNER", "MANAGER").contains(manager.get().getRoleCode())
                        && pinHash != null
                        && encoder.matches(request.pin(), pinHash);
        if (!valid) {
            recordFailure(tenant, request.approverId());
            log.warn("Receipt approval credential rejected in current scope");
            return new Result(403, "Invalid approval credentials or permissions", null);
        }

        clearFailures(tenant, request.approverId());
        UUID approvalId = UUID.randomUUID();
        // Issue time follows the approver lock/PIN check, not the start of an older transaction.
        jdbc.update(
                """
                insert into receipt_approvals(
                    request_id,tenant_id,branch_id,action_type,target_id,fingerprint,
                    requested_by,approved_by,reason,created_at,expires_at)
                select ?,?,?,?,?,?,?,?,?,issued_at,issued_at+interval '5 minutes'
                from (select clock_timestamp() as issued_at) issue
                """,
                approvalId,
                tenant,
                branch,
                request.actionType(),
                request.targetId(),
                request.fingerprint(),
                requester,
                request.approverId(),
                request.reason());
        return new Result(200, "Approved", get(requester, approvalId));
    }

    public Result enroll(UUID userId, PinEnrollment input) {
        scope();
        UUID tenant = TenantContextHolder.requireTenantId();
        if (lockApprover(tenant, userId)) {
            return new Result(429, "Approval credential is temporarily locked", null);
        }

        var user = users.findById(userId);
        boolean valid =
                user.isPresent()
                        && tenant.equals(user.get().getTenantId())
                        && user.get().getStatus() == UserStatus.ACTIVE
                        && Set.of("OWNER", "MANAGER").contains(user.get().getRoleCode())
                        && user.get().getPasswordHash() != null
                        && encoder.matches(input.currentCredential(), user.get().getPasswordHash());
        if (!valid) {
            recordFailure(tenant, userId);
            log.warn("Receipt approval credential rejected in current scope");
            return new Result(403, "Invalid current credential or permissions", null);
        }

        String pinHash = encoder.encode(input.newPin());
        // Both first enrollment and replacement invalidate earlier grants in serialized write
        // order.
        jdbc.update(
                """
                insert into receipt_approver_pins(tenant_id,user_id,pin_hash,updated_at)
                values (?,?,?,clock_timestamp())
                on conflict(tenant_id,user_id) do update
                set pin_hash=excluded.pin_hash,updated_at=excluded.updated_at
                """,
                tenant,
                userId,
                pinHash);
        clearFailures(tenant, userId);
        return new Result(200, "Approval PIN configured", null);
    }

    public Approval get(UUID requester, UUID id) {
        scope();
        var rows =
                jdbc.query(
                        """
                        select approval.* from receipt_approvals approval
                        where request_id=? and tenant_id=? and branch_id=? and requested_by=?
                          and status='APPROVED' and expires_at>clock_timestamp()
                          and not exists(
                            select 1 from receipt_approver_pins pin
                            where pin.tenant_id=approval.tenant_id and pin.user_id=approval.approved_by
                              and pin.updated_at>approval.created_at)
                        """,
                        (row, rowNumber) ->
                                new Approval(
                                        id,
                                        row.getObject("tenant_id", UUID.class),
                                        row.getObject("branch_id", UUID.class),
                                        row.getString("action_type"),
                                        row.getObject("target_id", UUID.class),
                                        row.getString("fingerprint"),
                                        row.getObject("requested_by", UUID.class),
                                        row.getObject("approved_by", UUID.class),
                                        row.getTimestamp("expires_at").toInstant()),
                        id,
                        TenantContextHolder.requireTenantId(),
                        TenantContextHolder.requireBranchId(),
                        requester);
        if (rows.isEmpty()) {
            log.warn("Receipt approval unavailable in current scope");
            throw new AccessDeniedException("Approval missing, expired or outside scope");
        }
        var approval = rows.getFirst();
        var approver = users.findById(approval.approvedBy());
        if (approver.isEmpty()
                || !approval.tenantId().equals(approver.get().getTenantId())
                || approver.get().getStatus() != UserStatus.ACTIVE
                || !Set.of("OWNER", "MANAGER").contains(approver.get().getRoleCode())) {
            throw new BadRequestException("Approver no longer has permission");
        }
        return approval;
    }

    boolean lockApprover(UUID tenant, UUID approver) {
        jdbc.update(
                """
                insert into receipt_pin_attempts(tenant_id,approver_id)
                values (?,?) on conflict do nothing
                """,
                tenant,
                approver);
        // Evaluate the deadline after acquiring the row lock, including time spent waiting for it.
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        """
                        with locked as materialized (
                            select locked_until from receipt_pin_attempts
                            where tenant_id=? and approver_id=? for update)
                        select coalesce(locked_until>clock_timestamp(),false) from locked
                        """,
                        Boolean.class,
                        tenant,
                        approver));
    }

    boolean recordFailure(UUID tenant, UUID approver) {
        // Invalid credentials are a returned result so the caller's transaction commits the
        // counter.
        return jdbc.queryForObject(
                """
                with decision as materialized (select clock_timestamp() as attempted_at)
                update receipt_pin_attempts
                set failures=case
                        when locked_until is not null and locked_until<=attempted_at then 1
                        else failures+1 end,
                    locked_until=case
                        when (case when locked_until is not null and locked_until<=attempted_at then 1
                                   else failures+1 end)>=3
                        then attempted_at+interval '5 minutes' else null end
                from decision where tenant_id=? and approver_id=?
                returning locked_until is not null
                """,
                Boolean.class,
                tenant,
                approver);
    }

    void clearFailures(UUID tenant, UUID approver) {
        jdbc.update(
                """
                update receipt_pin_attempts set failures=0,locked_until=null
                where tenant_id=? and approver_id=?
                """,
                tenant,
                approver);
    }
}
