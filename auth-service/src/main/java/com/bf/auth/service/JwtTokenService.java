package com.bf.auth.service;

import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;

import java.util.UUID;

public interface JwtTokenService {

    /**
     * Generates a signed RSA-256 JWT token for authenticated staff.
     *
     * @param staff the authenticated staff User entity
     * @param tenantId the current tenant UUID
     * @param customExpirationSeconds optional store-specific token duration in seconds (or null for
     *     default)
     * @return serialized signed JWT string
     */
    String generateStaffToken(User staff, UUID tenantId, Long customExpirationSeconds);

    /** Issues an OWNER token for an explicitly validated active branch, capped at 15 minutes. */
    String generateOwnerBranchToken(User owner, UUID tenantId, UUID branchId);

    /** Generates a signed RSA-256 JWT token with default expiration. */
    default String generateStaffToken(User staff, UUID tenantId) {
        return generateStaffToken(staff, tenantId, null);
    }

    /**
     * Generates a signed RSA-256 JWT token for Platform Administrator (SUPER_ADMIN).
     *
     * @param admin the authenticated SUPER_ADMIN User entity
     * @param customExpirationSeconds optional duration in seconds (or null for default)
     * @return serialized signed JWT string
     */
    String generatePlatformAdminToken(User admin, Long customExpirationSeconds);

    /**
     * Generates a signed RSA-256 JWT token for Platform Administrator (SUPER_ADMIN) with default
     * expiration.
     */
    default String generatePlatformAdminToken(User admin) {
        return generatePlatformAdminToken(admin, null);
    }

    /**
     * Generates a signed RSA-256 JWT token for delegated support access to a tenant.
     *
     * @param admin the authenticated SUPER_ADMIN User entity
     * @param targetTenant the target Tenant entity being accessed
     * @param ticketNumber the support ticket number
     * @param sessionId the unique support access session UUID
     * @param customExpirationSeconds duration of support access in seconds
     * @return serialized signed JWT string
     */
    String generateSupportAccessToken(
            User admin,
            Tenant targetTenant,
            String ticketNumber,
            UUID sessionId,
            Long customExpirationSeconds);

    /** Returns default token expiration in seconds. */
    long getExpirationSeconds();
}
