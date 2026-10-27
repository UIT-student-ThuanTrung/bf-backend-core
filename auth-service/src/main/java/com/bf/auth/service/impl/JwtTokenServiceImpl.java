package com.bf.auth.service.impl;

import com.bf.auth.config.JwtProperties;
import com.bf.auth.config.RsaKeyProvider;
import com.bf.auth.entity.Branch;
import com.bf.auth.entity.User;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.repository.UserRoleRepository;
import com.bf.auth.service.JwtTokenService;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
public class JwtTokenServiceImpl implements JwtTokenService {

    private final JwtProperties jwtProperties;
    private final RsaKeyProvider rsaKeyProvider;
    private final UserRoleRepository userRoleRepository;
    private final BranchRepository branchRepository;

    public JwtTokenServiceImpl(JwtProperties jwtProperties, RsaKeyProvider rsaKeyProvider) {
        this(jwtProperties, rsaKeyProvider, null, null);
    }

    @Autowired
    public JwtTokenServiceImpl(JwtProperties jwtProperties,
                               RsaKeyProvider rsaKeyProvider,
                               @Autowired(required = false) UserRoleRepository userRoleRepository,
                               @Autowired(required = false) BranchRepository branchRepository) {
        this.jwtProperties = jwtProperties;
        this.rsaKeyProvider = rsaKeyProvider;
        this.userRoleRepository = userRoleRepository;
        this.branchRepository = branchRepository;
    }

    @Override
    public String generateStaffToken(User staff, UUID tenantId, Long customExpirationSeconds) {
        try {
            Instant now = Instant.now();
            long expSeconds = (customExpirationSeconds != null && customExpirationSeconds > 0)
                    ? customExpirationSeconds
                    : jwtProperties.getExpirationSeconds();
            Instant expiresAt = now.plusSeconds(expSeconds);

            // Fetch roles from single source of truth: user_roles table
            List<String> roles = userRoleRepository != null
                    ? userRoleRepository.findRoleCodesByUserId(staff.getId())
                    : Collections.emptyList();
            String primaryRole = !roles.isEmpty() ? roles.get(0) : staff.getRoleCode();

            // Fetch default branch for tenant
            UUID branchId = branchRepository != null
                    ? branchRepository.findByTenantIdAndIsDefaultTrue(tenantId)
                        .map(Branch::getId)
                        .orElse(null)
                    : null;

            JWTClaimsSet.Builder claimsBuilder = new JWTClaimsSet.Builder()
                    .subject(staff.getId().toString())
                    .issuer(jwtProperties.getIssuer())
                    .issueTime(Date.from(now))
                    .expirationTime(Date.from(expiresAt))
                    .jwtID(UUID.randomUUID().toString())
                    .claim("tenant_id", tenantId.toString())
                    .claim("role", primaryRole != null ? primaryRole : "STAFF")
                    .claim("roles", roles)
                    .claim("username", staff.getUsername())
                    .claim("full_name", staff.getFullName());

            if (branchId != null) {
                claimsBuilder.claim("branch_id", branchId.toString());
            }

            JWTClaimsSet claimsSet = claimsBuilder.build();

            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                    .keyID(jwtProperties.getKeyId())
                    .type(JOSEObjectType.JWT)
                    .build();

            SignedJWT signedJWT = new SignedJWT(header, claimsSet);
            JWSSigner signer = new RSASSASigner(rsaKeyProvider.getPrivateKey());
            signedJWT.sign(signer);

            String token = signedJWT.serialize();
            log.info("Generated RS256 JWT for staff user '{}' (ID: {}), tenant '{}', branch '{}', expires in {}s",
                    staff.getUsername(), staff.getId(), tenantId, branchId, expSeconds);

            return token;
        } catch (Exception e) {
            log.error("Failed to generate RSA-256 JWT for user '{}': {}", staff.getUsername(), e.getMessage(), e);
            throw new IllegalStateException("Could not generate JWT authentication token", e);
        }
    }

    @Override
    public long getExpirationSeconds() {
        return jwtProperties.getExpirationSeconds();
    }
}
