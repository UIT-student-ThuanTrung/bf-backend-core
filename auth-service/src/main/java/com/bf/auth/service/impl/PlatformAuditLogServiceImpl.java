package com.bf.auth.service.impl;

import com.bf.auth.service.AuthSqlScope;

import com.bf.auth.dto.response.PageResponse;
import com.bf.auth.dto.response.PlatformAuditLogResponse;
import com.bf.auth.entity.PlatformAuditLog;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.AuditAction;
import com.bf.auth.repository.PlatformAuditLogRepository;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.repository.specification.PlatformAuditLogSpecification;
import com.bf.auth.service.PlatformAuditLogService;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformAuditLogServiceImpl implements PlatformAuditLogService {

    private final PlatformAuditLogRepository platformAuditLogRepository;
    private final TenantRepository tenantRepository;
    private final AuthSqlScope sqlScope;
    private final UserRepository userRepository;

    @Override
    @Transactional
    public void logTenantRead(
            UUID adminId, UUID tenantId, String operation, String ipAddress, String userAgent) {
        sqlScope.subject(adminId);
        User admin =
                TenantContextHolder.executeAsSystem(
                        () ->
                                userRepository
                                        .findById(adminId)
                                        .orElseThrow(
                                                () ->
                                                        new ResourceNotFoundException(
                                                                "Admin not found")));
        logAction(
                adminId,
                admin.getUsername(),
                AuditAction.TENANT_READ,
                tenantId,
                "Platform tenant read",
                Map.of("operation", operation),
                ipAddress,
                userAgent);
    }

    private static final Set<String> SENSITIVE_KEYS =
            Set.of("password", "pin", "secret", "totpsecret", "token", "rawtoken", "refreshtoken");

    @Override
    @Transactional
    public void logAction(
            UUID adminId,
            String adminUsername,
            AuditAction action,
            UUID targetTenantId,
            String reason,
            Map<String, Object> details,
            String ipAddress,
            String userAgent) {
        String sanitizedReason =
                (reason != null && !reason.isBlank()) ? reason.trim() : action.name();
        Map<String, Object> sanitizedDetails = sanitizeDetails(details);

        PlatformAuditLog auditLog =
                PlatformAuditLog.builder()
                        .adminId(adminId)
                        .adminUsername(adminUsername != null ? adminUsername : "Unknown")
                        .action(action)
                        .targetTenantId(targetTenantId)
                        .reason(sanitizedReason)
                        .details(sanitizedDetails)
                        .ipAddress(ipAddress)
                        .userAgent(userAgent)
                        .build();

        platformAuditLogRepository.save(auditLog);
        log.info(
                "Platform audit recorded: action='{}', admin='{}', targetTenant='{}', reason='{}'",
                action,
                adminUsername,
                targetTenantId,
                sanitizedReason);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<PlatformAuditLogResponse> searchAuditLogs(
            AuditAction action,
            UUID targetTenantId,
            UUID adminId,
            Instant fromDate,
            Instant toDate,
            Pageable pageable) {
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new BadRequestException("fromDate must be before or equal to toDate");
        }

        Specification<PlatformAuditLog> spec =
                PlatformAuditLogSpecification.withFilters(
                        action, targetTenantId, adminId, fromDate, toDate);

        Page<PlatformAuditLog> page = platformAuditLogRepository.findAll(spec, pageable);

        // Batch load tenants to avoid N+1 query
        Set<UUID> tenantIds =
                page.getContent().stream()
                        .map(PlatformAuditLog::getTargetTenantId)
                        .filter(Objects::nonNull)
                        .collect(Collectors.toSet());

        Map<UUID, Tenant> tenantMap =
                tenantIds.isEmpty()
                        ? Collections.emptyMap()
                        : tenantRepository.findAllById(tenantIds).stream()
                                .collect(Collectors.toMap(Tenant::getId, Function.identity()));

        Page<PlatformAuditLogResponse> responsePage =
                page.map(
                        logEntry -> {
                            Tenant targetTenant =
                                    (logEntry.getTargetTenantId() != null)
                                            ? tenantMap.get(logEntry.getTargetTenantId())
                                            : null;
                            return toResponse(logEntry, targetTenant);
                        });

        return PageResponse.from(responsePage);
    }

    @Override
    @Transactional(readOnly = true)
    public PlatformAuditLogResponse getAuditLogDetail(UUID logId) {
        PlatformAuditLog auditLog =
                platformAuditLogRepository
                        .findById(logId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Platform audit log not found with id: " + logId));

        Tenant targetTenant =
                (auditLog.getTargetTenantId() != null)
                        ? tenantRepository.findById(auditLog.getTargetTenantId()).orElse(null)
                        : null;

        return toResponse(auditLog, targetTenant);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<PlatformAuditLogResponse> getTenantAuditTrail(
            UUID tenantId, Pageable pageable) {
        if (!tenantRepository.existsById(tenantId)) {
            throw new ResourceNotFoundException("Tenant not found with id: " + tenantId);
        }

        return searchAuditLogs(null, tenantId, null, null, null, pageable);
    }

    private PlatformAuditLogResponse toResponse(PlatformAuditLog logEntry, Tenant tenant) {
        return new PlatformAuditLogResponse(
                logEntry.getId(),
                logEntry.getAdminId(),
                logEntry.getAdminUsername(),
                logEntry.getAction(),
                logEntry.getTargetTenantId(),
                tenant != null ? tenant.getTenantCode() : null,
                tenant != null ? tenant.getTenantName() : null,
                logEntry.getDetails(),
                logEntry.getReason(),
                logEntry.getIpAddress(),
                logEntry.getUserAgent(),
                logEntry.getCreatedAt());
    }

    private Map<String, Object> sanitizeDetails(Map<String, Object> details) {
        if (details == null || details.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<String, Object> sanitized = new HashMap<>();
        for (Map.Entry<String, Object> entry : details.entrySet()) {
            String key = entry.getKey();
            if (key != null && SENSITIVE_KEYS.contains(key.toLowerCase())) {
                sanitized.put(key, "******");
            } else {
                sanitized.put(key, entry.getValue());
            }
        }
        return sanitized;
    }
}
