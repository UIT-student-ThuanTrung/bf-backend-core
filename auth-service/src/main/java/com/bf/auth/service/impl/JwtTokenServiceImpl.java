package com.bf.auth.service.impl;

import com.bf.auth.config.AccessRevocationFilter;
import com.bf.auth.config.AccessRevocationFilter.OwnerAdmission;
import com.bf.auth.config.JwtProperties;
import com.bf.auth.config.RsaKeyProvider;
import com.bf.auth.entity.Branch;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.repository.UserRoleRepository;
import com.bf.auth.service.AccessRevocationStore;
import com.bf.auth.service.JwtTokenService;
import com.bf.common.multitenancy.TenantContextHolder;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.time.Instant;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class JwtTokenServiceImpl implements JwtTokenService {

    private final AccessRevocationStore accessStore;
    private final JwtProperties jwtProperties;
    private final RsaKeyProvider rsaKeyProvider;
    private final UserRoleRepository userRoleRepository;
    private final BranchRepository branchRepository;

    @Override
    public String generateStaffToken(User staff, UUID tenantId, Long customExpirationSeconds) {
        return generateTenantToken(staff, tenantId, customExpirationSeconds, null);
    }

    @Override
    public String generateOwnerBranchToken(User owner, UUID tenantId, UUID branchId) {
        if (!"OWNER".equals(owner.getRoleCode())
                || branchId == null
                || branchRepository == null
                || branchRepository
                        .findByIdAndTenantId(branchId, tenantId)
                        .filter(b -> "ACTIVE".equals(b.getStatus()))
                        .isEmpty()) {
            throw new RevocationOperationException(403);
        }
        return generateTenantToken(owner, tenantId, 900L, branchId);
    }

    private void enforceOwnerAdmission(User user, long signingRevision) {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request == null || !"OWNER".equals(user.getRoleCode())) {
            return;
        }
        Object admission = request.getAttribute(
                AccessRevocationFilter.OWNER_ADMISSION_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        if (admission instanceof OwnerAdmission owner
                && (!user.getId().toString().equals(owner.userId()) || signingRevision != owner.revision())) {
            throw new RevocationOperationException(401);
        }
    }

    private String generateTenantToken(
            User staff, UUID tenantId, Long customExpirationSeconds, UUID selectedBranch) {
        try {
            accessStore.tenantScope(tenantId);
            var snapshot = accessStore.issuance(staff.getId(), tenantId);
            enforceOwnerAdmission(staff, snapshot.userRevision());
            Instant now = snapshot.now();
            long expSeconds =
                    (customExpirationSeconds != null && customExpirationSeconds > 0)
                            ? customExpirationSeconds
                            : jwtProperties.getExpirationSeconds();
            Instant expiresAt = now.plusSeconds(expSeconds);

            // Fetch roles from single source of truth: user_roles table
            List<String> roles =
                    userRoleRepository != null
                            ? userRoleRepository.findRoleCodesByUserId(staff.getId())
                            : Collections.emptyList();
            String primaryRole =
                    selectedBranch != null
                            ? "OWNER"
                            : (!roles.isEmpty() ? roles.get(0) : staff.getRoleCode());

            // Resolve branch for staff:
            // 1. If staff is assigned to a specific branch in DB, prioritize it
            UUID branchId = staff.getBranchId();
            if ("OWNER".equals(staff.getRoleCode()) && !tenantId.equals(staff.getTenantId())) {
                // An owner's home-store branch cannot become authority in another owned store.
                branchId = null;
            }

            // 2. If staff has no fixed branch, check if request context has a valid branch for this
            // tenant
            if (branchId == null) {
                UUID contextBranchId = TenantContextHolder.getBranchId();
                if (contextBranchId != null && branchRepository != null) {
                    branchId =
                            branchRepository
                                    .findById(contextBranchId)
                                    .filter(b -> tenantId.equals(b.getTenantId()))
                                    .map(Branch::getId)
                                    .orElse(null);
                }
            }

            // 3. Fallback to default branch or single branch of tenant
            if (branchId == null && branchRepository != null) {
                branchId =
                        branchRepository
                                .findByTenantIdAndIsDefaultTrue(tenantId)
                                .map(Branch::getId)
                                .orElseGet(
                                        () -> {
                                            List<Branch> branches =
                                                    branchRepository.findByTenantId(tenantId);
                                            return branches.size() == 1
                                                    ? branches.get(0).getId()
                                                    : null;
                                        });
            }

            if (selectedBranch != null) {
                branchId = selectedBranch;
            }

            JWTClaimsSet.Builder claimsBuilder =
                    new JWTClaimsSet.Builder()
                            .subject(staff.getId().toString())
                            .issuer(jwtProperties.getIssuer())
                            .audience(List.of(staffWebsocketAudience()))
                            .issueTime(Date.from(now))
                            .expirationTime(Date.from(expiresAt))
                            .jwtID(UUID.randomUUID().toString())
                            .claim("access_version", 1L)
                            .claim("security_revision", snapshot.userRevision())
                            .claim("tenant_revision", snapshot.tenantRevision())
                            .claim("access_profile", "STAFF")
                            .claim("tenant_id", tenantId.toString())
                            .claim("role", primaryRole != null ? primaryRole : "STAFF")
                            .claim("roles", roles)
                            .claim("username", staff.getUsername())
                            .claim("full_name", staff.getFullName());

            if (branchId != null) {
                claimsBuilder.claim("branch_id", branchId.toString());
            }

            JWTClaimsSet claimsSet = claimsBuilder.build();

            JWSHeader header =
                    new JWSHeader.Builder(JWSAlgorithm.RS256)
                            .keyID(jwtProperties.getKeyId())
                            .type(JOSEObjectType.JWT)
                            .build();

            SignedJWT signedJWT = new SignedJWT(header, claimsSet);
            JWSSigner signer = new RSASSASigner(rsaKeyProvider.getPrivateKey());
            signedJWT.sign(signer);

            String token = signedJWT.serialize();
            log.info(
                    "Generated RS256 JWT for staff user '{}' (ID: {}), tenant '{}', branch '{}',"
                            + " expires in {}s",
                    staff.getUsername(),
                    staff.getId(),
                    tenantId,
                    branchId,
                    expSeconds);

            return token;
        } catch (RevocationOperationException authorityFailure) {
            throw authorityFailure;
        } catch (Exception e) {
            log.error(
                    "Failed to generate RSA-256 JWT for user '{}': {}",
                    staff.getUsername(),
                    e.getMessage(),
                    e);
            throw new IllegalStateException("Could not generate JWT authentication token", e);
        }
    }

    private String staffWebsocketAudience() {
        String audience = jwtProperties.getTableWebsocketAudience();
        if (audience == null || audience.isBlank()) {
            throw new IllegalStateException("Staff WebSocket audience is not configured");
        }
        return audience;
    }

    @Override
    public String generatePlatformAdminToken(User admin, Long customExpirationSeconds) {
        try {
            var snapshot = accessStore.issuance(admin.getId(), null);
            Instant now = snapshot.now();
            long expSeconds =
                    (customExpirationSeconds != null && customExpirationSeconds > 0)
                            ? customExpirationSeconds
                            : jwtProperties.getExpirationSeconds();
            Instant expiresAt = now.plusSeconds(expSeconds);

            JWTClaimsSet claimsSet =
                    new JWTClaimsSet.Builder()
                            .subject(admin.getId().toString())
                            .issuer(jwtProperties.getIssuer())
                            .issueTime(Date.from(now))
                            .expirationTime(Date.from(expiresAt))
                            .jwtID(UUID.randomUUID().toString())
                            .claim("access_version", 1L)
                            .claim("security_revision", snapshot.userRevision())
                            .claim("tenant_revision", snapshot.tenantRevision())
                            .claim("access_profile", "ADMIN")
                            .claim("role", "SUPER_ADMIN")
                            .claim("username", admin.getUsername())
                            .claim("full_name", admin.getFullName())
                            .claim("is_platform_admin", true)
                            .build();

            JWSHeader header =
                    new JWSHeader.Builder(JWSAlgorithm.RS256)
                            .keyID(jwtProperties.getKeyId())
                            .type(JOSEObjectType.JWT)
                            .build();

            SignedJWT signedJWT = new SignedJWT(header, claimsSet);
            JWSSigner signer = new RSASSASigner(rsaKeyProvider.getPrivateKey());
            signedJWT.sign(signer);

            String token = signedJWT.serialize();
            log.info(
                    "Generated RS256 JWT for platform admin '{}' (ID: {}), expires in {}s",
                    admin.getUsername(),
                    admin.getId(),
                    expSeconds);

            return token;
        } catch (RevocationOperationException authorityFailure) {
            throw authorityFailure;
        } catch (Exception e) {
            log.error(
                    "Failed to generate RSA-256 JWT for admin '{}': {}",
                    admin.getUsername(),
                    e.getMessage(),
                    e);
            throw new IllegalStateException(
                    "Could not generate JWT authentication token for admin", e);
        }
    }

    @Override
    public String generateSupportAccessToken(
            User admin,
            Tenant targetTenant,
            String ticketNumber,
            UUID sessionId,
            Long customExpirationSeconds) {
        try {
            var snapshot = accessStore.issuance(admin.getId(), targetTenant.getId());
            Instant now = snapshot.now();
            long expSeconds =
                    (customExpirationSeconds != null && customExpirationSeconds > 0)
                            ? customExpirationSeconds
                            : 1800; // Mặc định 30 phút
            Instant expiresAt = now.plusSeconds(expSeconds);

            Instant sessionDeadline =
                    accessStore.supportDeadline(sessionId, admin.getId(), targetTenant.getId());
            if (sessionDeadline.isBefore(expiresAt)) {
                expiresAt = sessionDeadline;
            }

            JWTClaimsSet claimsSet =
                    new JWTClaimsSet.Builder()
                            .subject(admin.getId().toString())
                            .issuer(jwtProperties.getIssuer())
                            .issueTime(Date.from(now))
                            .expirationTime(Date.from(expiresAt))
                            .jwtID(UUID.randomUUID().toString())
                            .claim("access_version", 1L)
                            .claim("security_revision", snapshot.userRevision())
                            .claim("tenant_revision", snapshot.tenantRevision())
                            .claim("role", "SUPER_ADMIN")
                            .claim("username", admin.getUsername())
                            .claim("full_name", admin.getFullName())
                            .claim("tenant_id", targetTenant.getId().toString())
                            .claim("tenant_code", targetTenant.getTenantCode())
                            .claim("is_platform_admin", true)
                            .claim("is_support_access", true)
                            .claim("access_profile", "SUPPORT")
                            .claim("support_ticket", ticketNumber)
                            .claim("support_session_id", sessionId.toString())
                            .build();

            JWSHeader header =
                    new JWSHeader.Builder(JWSAlgorithm.RS256)
                            .keyID(jwtProperties.getKeyId())
                            .type(JOSEObjectType.JWT)
                            .build();

            SignedJWT signedJWT = new SignedJWT(header, claimsSet);
            JWSSigner signer = new RSASSASigner(rsaKeyProvider.getPrivateKey());
            signedJWT.sign(signer);

            String token = signedJWT.serialize();
            log.info(
                    "Generated Support Access RS256 JWT for admin '{}' into tenant '{}' ({}),"
                            + " session '{}', ticket '{}', expires in {}s",
                    admin.getUsername(),
                    targetTenant.getTenantCode(),
                    targetTenant.getId(),
                    sessionId,
                    ticketNumber,
                    expSeconds);

            return token;
        } catch (RevocationOperationException authorityFailure) {
            throw authorityFailure;
        } catch (Exception e) {
            log.error(
                    "Failed to generate Support Access JWT for admin '{}': {}",
                    admin.getUsername(),
                    e.getMessage(),
                    e);
            throw new IllegalStateException(
                    "Could not generate Support Access JWT authentication token", e);
        }
    }

    @Override
    public long getExpirationSeconds() {
        return jwtProperties.getExpirationSeconds();
    }
}
