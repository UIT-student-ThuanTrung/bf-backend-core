package com.bf.auth.service.impl;

import com.bf.auth.dto.projection.PlanCountProjection;
import com.bf.auth.dto.request.ChangePlanRequest;
import com.bf.auth.dto.request.UpdateTenantStatusRequest;
import com.bf.auth.dto.response.TenantDetailPlatformResponse;
import com.bf.auth.dto.response.TenantLockPreparationResponse;
import com.bf.auth.dto.response.TenantMetricsResponse;
import com.bf.auth.dto.response.TenantPlatformSummaryResponse;
import com.bf.auth.entity.PlatformAuditLog;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.AuditAction;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.repository.PlatformAuditLogRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.TenantSupportAccessLogRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.AccessRevocationStore;
import com.bf.auth.service.PlatformTenantService;
import com.bf.auth.service.TenantLockConfirmationService;
import com.bf.auth.service.TokenRevocationService;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformTenantServiceImpl implements PlatformTenantService {
    private final AccessRevocationStore accessStore;

    private final TenantRepository tenantRepository;
    private final UserRepository userRepository;
    private final PlatformAuditLogRepository platformAuditLogRepository;
    private final TenantSupportAccessLogRepository tenantSupportAccessLogRepository;
    private final TokenRevocationService tokenRevocationService;
    private final TenantLockConfirmationService lockConfirmations;

    @Override
    @Transactional
    public TenantLockPreparationResponse prepareTenantLock(
            UUID tenantId,
            UpdateTenantStatusRequest request,
            UUID adminId,
            String ipAddress,
            String userAgent) {
        accessStore.lockTenant(tenantId);
        Tenant tenant =
                tenantRepository
                        .findById(tenantId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tenant not found"));
        if (tenant.getStatus() != TenantStatus.ACTIVE) {
            throw new IdentityOperationException(409, "TENANT_NOT_ACTIVE");
        }
        var prepared = lockConfirmations.prepare(tenantId, adminId, request);
        accessStore.subject(adminId);
        User admin =
                TenantContextHolder.executeAsSystem(
                        () ->
                                userRepository
                                        .findById(adminId)
                                        .orElseThrow(
                                                () ->
                                                        new ResourceNotFoundException(
                                                                "Admin not found")));
        platformAuditLogRepository.save(
                PlatformAuditLog.builder()
                        .adminId(adminId)
                        .adminUsername(admin.getUsername())
                        .action(AuditAction.TENANT_LOCK_PREPARED)
                        .targetTenantId(tenantId)
                        .reason(
                                request.reason() == null || request.reason().isBlank()
                                        ? "Tenant lock prepared"
                                        : request.reason())
                        .details(
                                Map.of(
                                        "targetStatus",
                                        request.status().name(),
                                        "expiresAt",
                                        prepared.expiresAt().toString()))
                        .ipAddress(ipAddress)
                        .userAgent(userAgent)
                        .build());
        return new TenantLockPreparationResponse(
                tenantId,
                tenant.getTenantCode(),
                tenant.getTenantName(),
                request.status(),
                request.reason(),
                prepared.proof(),
                prepared.expiresAt());
    }

    @Override
    @Transactional(readOnly = true)
    public Page<TenantPlatformSummaryResponse> getTenants(
            String search, TenantStatus status, SubscriptionPlan plan, Pageable pageable) {
        accessStore.ownerDirectory();
        String keyword = (search != null && !search.isBlank()) ? search.trim() : null;
        return TenantContextHolder.executeAsSystem(
                () -> tenantRepository.searchTenants(keyword, status, plan, pageable));
    }

    @Override
    @Transactional(readOnly = true)
    public TenantDetailPlatformResponse getTenantDetail(UUID tenantId) {
        Tenant tenant =
                tenantRepository
                        .findById(tenantId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Tenant not found with id: " + tenantId));

        accessStore.subject(tenant.getOwnerId());
        User owner =
                (tenant.getOwnerId() != null)
                        ? TenantContextHolder.executeAsSystem(
                                () -> userRepository.findById(tenant.getOwnerId()).orElse(null))
                        : null;

        accessStore.supportScope(tenantId, null);
        boolean hasActiveSupportSession =
                tenantSupportAccessLogRepository
                        .findFirstByTenantIdAndRevokedAtIsNullAndExpiresAtAfterOrderByCreatedAtDesc(
                                tenantId, accessStore.now())
                        .isPresent();

        return new TenantDetailPlatformResponse(
                tenant.getId(),
                tenant.getTenantCode(),
                tenant.getTenantName(),
                tenant.getStatus(),
                tenant.getSubscriptionPlan(),
                tenant.getPlanExpiresAt(),
                tenant.getSuspensionReason(),
                tenant.getSuspendedAt(),
                tenant.getCreatedAt(),
                owner != null ? owner.getId() : null,
                owner != null ? owner.getFullName() : null,
                owner != null ? owner.getPhone() : null,
                owner != null ? owner.getEmail() : null,
                owner != null ? owner.getUsername() : null,
                hasActiveSupportSession);
    }

    @Override
    @Transactional
    public TenantPlatformSummaryResponse updateTenantStatus(
            UUID tenantId,
            UpdateTenantStatusRequest request,
            UUID adminId,
            String ipAddress,
            String userAgent) {
        accessStore.lockTenant(tenantId);

        Tenant tenant =
                tenantRepository
                        .findById(tenantId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Tenant not found with id: " + tenantId));

        accessStore.subject(adminId);
        User admin =
                TenantContextHolder.executeAsSystem(
                        () ->
                                userRepository
                                        .findById(adminId)
                                        .orElseThrow(
                                                () ->
                                                        new ResourceNotFoundException(
                                                                "Admin not found with id: "
                                                                        + adminId)));

        TenantStatus previousStatus = tenant.getStatus();
        TenantStatus newStatus = request.status();

        if (previousStatus == newStatus
                && Objects.equals(tenant.getSuspensionReason(), request.reason())) {
            accessStore.subject(tenant.getOwnerId());
            User currentOwner =
                    tenant.getOwnerId() == null
                            ? null
                            : TenantContextHolder.executeAsSystem(
                                    () ->
                                            userRepository
                                                    .findById(tenant.getOwnerId())
                                                    .orElse(null));
            return toSummaryResponse(tenant, currentOwner);
        }

        if (previousStatus == TenantStatus.ACTIVE
                && (newStatus == TenantStatus.SUSPENDED || newStatus == TenantStatus.INACTIVE)) {
            lockConfirmations.consume(tenantId, adminId, request);
        }
        tenant.setStatus(newStatus);
        if (newStatus == TenantStatus.SUSPENDED || newStatus == TenantStatus.INACTIVE) {
            tenant.setSuspensionReason(request.reason());
            tenant.setSuspendedAt(Instant.now());
            tokenRevocationService.revokeTenant(tenantId);
        } else if (newStatus == TenantStatus.ACTIVE) {
            tenant.setSuspensionReason(null);
            tenant.setSuspendedAt(null);
            tokenRevocationService.unrevokeTenant(tenantId);
        }
        tenantRepository.save(tenant);

        AuditAction auditAction =
                (newStatus == TenantStatus.ACTIVE)
                        ? AuditAction.TENANT_UNLOCK
                        : AuditAction.TENANT_LOCK;
        PlatformAuditLog auditLog =
                PlatformAuditLog.builder()
                        .adminId(admin.getId())
                        .adminUsername(admin.getUsername())
                        .action(auditAction)
                        .targetTenantId(tenantId)
                        .reason(
                                request.reason() != null && !request.reason().isBlank()
                                        ? request.reason()
                                        : ("Tenant status changed to " + newStatus))
                        .details(
                                Map.of(
                                        "previousStatus", previousStatus.name(),
                                        "newStatus", newStatus.name(),
                                        "reason", request.reason() != null ? request.reason() : ""))
                        .ipAddress(ipAddress)
                        .userAgent(userAgent)
                        .build();
        platformAuditLogRepository.save(auditLog);

        log.info(
                "Tenant '{}' status updated from {} to {} by admin '{}'",
                tenantId,
                previousStatus,
                newStatus,
                admin.getUsername());

        accessStore.subject(tenant.getOwnerId());
        User owner =
                (tenant.getOwnerId() != null)
                        ? TenantContextHolder.executeAsSystem(
                                () -> userRepository.findById(tenant.getOwnerId()).orElse(null))
                        : null;

        return toSummaryResponse(tenant, owner);
    }

    @Override
    @Transactional
    public TenantPlatformSummaryResponse updateSubscriptionPlan(
            UUID tenantId,
            ChangePlanRequest request,
            UUID adminId,
            String ipAddress,
            String userAgent) {
        Tenant tenant =
                tenantRepository
                        .findLockedById(tenantId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Tenant not found with id: " + tenantId));

        accessStore.subject(adminId);
        User admin =
                TenantContextHolder.executeAsSystem(
                        () ->
                                userRepository
                                        .findById(adminId)
                                        .orElseThrow(
                                                () ->
                                                        new ResourceNotFoundException(
                                                                "Admin not found with id: "
                                                                        + adminId)));

        SubscriptionPlan previousPlan = tenant.getSubscriptionPlan();
        Instant previousExpiresAt = tenant.getPlanExpiresAt();

        tenant.setSubscriptionPlan(request.plan());
        if (request.planExpiresAt() != null) {
            tenant.setPlanExpiresAt(request.planExpiresAt());
        }
        tenantRepository.save(tenant);

        PlatformAuditLog auditLog =
                PlatformAuditLog.builder()
                        .adminId(admin.getId())
                        .adminUsername(admin.getUsername())
                        .action(AuditAction.CHANGE_SUBSCRIPTION_PLAN)
                        .targetTenantId(tenantId)
                        .reason(request.reason())
                        .details(
                                Map.of(
                                        "previousPlan", previousPlan.name(),
                                        "newPlan", request.plan().name(),
                                        "previousPlanExpiresAt",
                                                previousExpiresAt != null
                                                        ? previousExpiresAt.toString()
                                                        : "",
                                        "newPlanExpiresAt",
                                                tenant.getPlanExpiresAt() != null
                                                        ? tenant.getPlanExpiresAt().toString()
                                                        : "",
                                        "reason", request.reason()))
                        .ipAddress(ipAddress)
                        .userAgent(userAgent)
                        .build();
        platformAuditLogRepository.save(auditLog);

        log.info(
                "Tenant '{}' subscription updated from {} to {} by admin '{}'",
                tenantId,
                previousPlan,
                request.plan(),
                admin.getUsername());

        accessStore.subject(tenant.getOwnerId());
        User owner =
                (tenant.getOwnerId() != null)
                        ? TenantContextHolder.executeAsSystem(
                                () -> userRepository.findById(tenant.getOwnerId()).orElse(null))
                        : null;

        return toSummaryResponse(tenant, owner);
    }

    @Override
    @Transactional(readOnly = true)
    public TenantMetricsResponse getTenantMetrics() {
        long total = tenantRepository.count();
        long active = tenantRepository.countByStatus(TenantStatus.ACTIVE);
        long suspended = tenantRepository.countByStatus(TenantStatus.SUSPENDED);
        long inactive = tenantRepository.countByStatus(TenantStatus.INACTIVE);

        Map<String, Long> planDistribution = new LinkedHashMap<>();
        for (SubscriptionPlan plan : SubscriptionPlan.values()) {
            planDistribution.put(plan.name(), 0L);
        }

        List<PlanCountProjection> projections = tenantRepository.countGroupedBySubscriptionPlan();
        if (projections != null) {
            for (PlanCountProjection p : projections) {
                if (p.getPlan() != null) {
                    planDistribution.put(p.getPlan().name(), p.getCount());
                }
            }
        }

        return new TenantMetricsResponse(total, active, suspended, inactive, planDistribution);
    }

    private TenantPlatformSummaryResponse toSummaryResponse(Tenant tenant, User owner) {
        return new TenantPlatformSummaryResponse(
                tenant.getId(),
                tenant.getTenantCode(),
                tenant.getTenantName(),
                tenant.getStatus(),
                tenant.getSubscriptionPlan(),
                tenant.getPlanExpiresAt(),
                tenant.getSuspensionReason(),
                tenant.getSuspendedAt(),
                tenant.getCreatedAt(),
                owner != null ? owner.getId() : null,
                owner != null ? owner.getFullName() : null,
                owner != null ? owner.getPhone() : null,
                owner != null ? owner.getEmail() : null);
    }
}
