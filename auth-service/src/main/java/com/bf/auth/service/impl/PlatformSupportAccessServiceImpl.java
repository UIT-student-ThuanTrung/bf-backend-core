package com.bf.auth.service.impl;

import com.bf.auth.dto.request.SupportAccessRequest;
import com.bf.auth.dto.response.PageResponse;
import com.bf.auth.dto.response.SupportAccessResponse;
import com.bf.auth.dto.response.TenantSupportAccessLogResponse;
import com.bf.auth.entity.PlatformAuditLog;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.TenantSupportAccessLog;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.AuditAction;
import com.bf.auth.repository.PlatformAuditLogRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.TenantSupportAccessLogRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.AccessRevocationStore;
import com.bf.auth.service.JwtTokenService;
import com.bf.auth.service.PlatformSupportAccessService;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformSupportAccessServiceImpl implements PlatformSupportAccessService {

    private final TenantRepository tenantRepository;
    private final UserRepository userRepository;
    private final TenantSupportAccessLogRepository tenantSupportAccessLogRepository;
    private final PlatformAuditLogRepository platformAuditLogRepository;
    private final JwtTokenService jwtTokenService;
    private final AccessRevocationStore accessStore;

    @Override
    @Transactional
    public SupportAccessResponse grantSupportAccess(
            UUID tenantId,
            SupportAccessRequest request,
            UUID adminId,
            String ipAddress,
            String userAgent) {
        if (!Boolean.TRUE.equals(request.consentVerified())) {
            throw new IllegalArgumentException(
                    "Support access to tenant data requires explicit Terms of Service consent"
                            + " verification");
        }

        int durationMinutes = (request.durationMinutes() != null) ? request.durationMinutes() : 30;
        if (durationMinutes < 15 || durationMinutes > 120) {
            throw new IllegalArgumentException(
                    "Support access duration must be between 15 and 120 minutes");
        }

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

        Instant now = accessStore.now();
        Instant expiresAt = now.plus(Duration.ofMinutes(durationMinutes));
        long durationSeconds = Duration.ofMinutes(durationMinutes).toSeconds();
        String consentBasis =
                (request.consentBasis() != null && !request.consentBasis().isBlank())
                        ? request.consentBasis()
                        : "TERMS_OF_SERVICE";

        accessStore.supportScope(tenantId, null);
        TenantSupportAccessLog accessLog =
                TenantSupportAccessLog.builder()
                        .tenantId(tenantId)
                        .adminId(admin.getId())
                        .ticketNumber(request.ticketNumber())
                        .reason(request.reason())
                        .consentBasis(consentBasis)
                        .expiresAt(expiresAt)
                        .build();
        TenantSupportAccessLog savedLog = tenantSupportAccessLogRepository.saveAndFlush(accessLog);
        if (savedLog == null || savedLog.getId() == null) {
            throw new IllegalStateException("Support session persistence failed");
        }
        UUID sessionId = savedLog.getId();

        String accessToken =
                jwtTokenService.generateSupportAccessToken(
                        admin, tenant, request.ticketNumber(), sessionId, durationSeconds);

        PlatformAuditLog auditLog =
                PlatformAuditLog.builder()
                        .adminId(admin.getId())
                        .adminUsername(admin.getUsername())
                        .action(AuditAction.SUPPORT_ACCESS_GRANTED)
                        .targetTenantId(tenantId)
                        .reason(request.reason())
                        .details(
                                Map.of(
                                        "sessionId", sessionId.toString(),
                                        "ticketNumber", request.ticketNumber(),
                                        "durationMinutes", durationMinutes,
                                        "consentBasis", consentBasis,
                                        "expiresAt", expiresAt.toString()))
                        .ipAddress(ipAddress)
                        .userAgent(userAgent)
                        .build();
        platformAuditLogRepository.save(auditLog);

        log.info(
                "Support access granted for admin '{}' into tenant '{}' ({}) with ticket '{}',"
                        + " session '{}', valid for {} min",
                admin.getUsername(),
                tenant.getTenantCode(),
                tenantId,
                request.ticketNumber(),
                sessionId,
                durationMinutes);

        return new SupportAccessResponse(
                sessionId,
                tenantId,
                tenant.getTenantCode(),
                request.ticketNumber(),
                request.reason(),
                consentBasis,
                expiresAt,
                accessToken,
                "Bearer",
                durationSeconds);
    }

    @Override
    @Transactional
    public void revokeSupportAccess(
            UUID sessionId, UUID adminId, String ipAddress, String userAgent) {
        accessStore.supportScope(TenantContextHolder.getTenantId(), sessionId);
        TenantSupportAccessLog accessLog =
                tenantSupportAccessLogRepository
                        .findLockedById(sessionId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Support access session not found with id: "
                                                        + sessionId));

        UUID requestedTenant = TenantContextHolder.getTenantId();
        if (requestedTenant != null && !requestedTenant.equals(accessLog.getTenantId())) {
            throw new ResourceNotFoundException("Support access session not found");
        }

        if (accessLog.getRevokedAt() != null) {
            log.info(
                    "Support access session '{}' was already revoked at {}",
                    sessionId,
                    accessLog.getRevokedAt());
            return;
        }

        accessLog.setRevokedAt(accessStore.now());
        tenantSupportAccessLogRepository.save(accessLog);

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

        PlatformAuditLog auditLog =
                PlatformAuditLog.builder()
                        .adminId(admin.getId())
                        .adminUsername(admin.getUsername())
                        .action(AuditAction.SUPPORT_ACCESS_REVOKED)
                        .targetTenantId(accessLog.getTenantId())
                        .reason("Support access session revoked early by administrator")
                        .details(
                                Map.of(
                                        "sessionId", sessionId.toString(),
                                        "ticketNumber", accessLog.getTicketNumber(),
                                        "revokedAt", accessLog.getRevokedAt().toString()))
                        .ipAddress(ipAddress)
                        .userAgent(userAgent)
                        .build();
        platformAuditLogRepository.save(auditLog);

        log.info(
                "Support access session '{}' for tenant '{}' revoked early by admin '{}'",
                sessionId,
                accessLog.getTenantId(),
                admin.getUsername());
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<TenantSupportAccessLogResponse> getSupportSessions(
            UUID tenantId, Pageable pageable) {
        if (!tenantRepository.existsById(tenantId)) {
            throw new ResourceNotFoundException("Tenant not found with id: " + tenantId);
        }

        accessStore.supportScope(tenantId, null);
        Page<TenantSupportAccessLog> page =
                tenantSupportAccessLogRepository.findByTenantIdOrderByCreatedAtDesc(
                        tenantId, pageable);

        Instant checkedAt = accessStore.now();
        Page<TenantSupportAccessLogResponse> responsePage =
                page.map(
                        logEntry -> {
                            accessStore.subject(logEntry.getAdminId());
                            User admin =
                                    TenantContextHolder.executeAsSystem(
                                            () ->
                                                    userRepository
                                                            .findById(logEntry.getAdminId())
                                                            .orElse(null));
                            String adminUsername =
                                    (admin != null) ? admin.getUsername() : "Unknown";
                            return new TenantSupportAccessLogResponse(
                                    logEntry.getId(),
                                    logEntry.getTenantId(),
                                    logEntry.getAdminId(),
                                    adminUsername,
                                    logEntry.getTicketNumber(),
                                    logEntry.getReason(),
                                    logEntry.getConsentBasis(),
                                    logEntry.getExpiresAt(),
                                    logEntry.getRevokedAt(),
                                    logEntry.getCreatedAt(),
                                    logEntry.getRevokedAt() == null
                                            && logEntry.getExpiresAt() != null
                                            && logEntry.getExpiresAt().isAfter(checkedAt));
                        });

        return PageResponse.from(responsePage);
    }
}
