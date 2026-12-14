package com.bf.auth.device;

import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.service.AccessVerificationService;
import com.nimbusds.jwt.SignedJWT;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
public class PosDeviceService {
    private final PosDeviceStore store;
    private final AccessVerificationService verification;

    public PosDeviceService(PosDeviceStore store, AccessVerificationService verification) {
        this.store = store;
        this.verification = verification;
    }

    @Transactional(readOnly = true)
    public List<PosDeviceApi.Device> branchDevices(UUID tenant, UUID branch) {
        store.prepareBranch(tenant, branch);
        return store.list(tenant, branch);
    }

    @Transactional(readOnly = true)
    public List<PosDeviceApi.Device> list(String authorization) {
        var scope = scope(authorization, "GET", "/api/v1/auth/pos-devices");
        return store.list(scope);
    }

    @Transactional
    public PosDeviceApi.Device register(String authorization, PosDeviceApi.Registration request) {
        var scope = scope(authorization, "POST", "/api/v1/auth/pos-devices");
        management(scope);
        store.lock(scope.tenant() + ":" + request.operationId());
        var prior = store.registration(scope, request.operationId());
        if (prior.isPresent()) {
            if (!prior.get().registeredBy().equals(scope.actor())
                    || !prior.get().label().equals(request.label().strip())) {
                throw new IdentityOperationException(409, "POS_DEVICE_REGISTRATION_CONFLICT");
            }
            return prior.get();
        }
        try {
            UUID id = store.insert(scope, request);
            recheck(scope, "POST", "/api/v1/auth/pos-devices");
            return store.find(scope, id, false).orElseThrow();
        } catch (DataIntegrityViolationException conflict) {
            throw new IdentityOperationException(409, "POS_DEVICE_REGISTRATION_CONFLICT");
        }
    }

    @Transactional
    public PosDeviceApi.Device revoke(String authorization, UUID device) {
        String path = "/api/v1/auth/pos-devices/" + device + "/revoke";
        var scope = scope(authorization, "POST", path);
        management(scope);
        store.lockBoundFamilies(scope, device);
        store.find(scope, device, true)
                .orElseThrow(() -> new IdentityOperationException(404, "POS_DEVICE_NOT_FOUND"));
        recheck(scope, "POST", path);
        store.revoke(scope, device);
        return store.find(scope, device, false).orElseThrow();
    }

    @Transactional
    public PosDeviceApi.Device bind(String authorization, UUID device) {
        String path = "/api/v1/auth/pos-devices/" + device + "/bind";
        var scope = scope(authorization, "POST", path);
        var family = store.family(scope);
        store.lock(family.sessionId() == null ? scope.key() : family.sessionId().toString());
        var selected =
                store.find(scope, device, true)
                        .filter(d -> "ACTIVE".equals(d.status()))
                        .orElseThrow(
                                () -> new IdentityOperationException(404, "POS_DEVICE_NOT_FOUND"));
        var old = store.binding(scope, family.sessionId());
        if (old.isPresent()) {
            verifyBinding(scope, old.get());
            if (!old.get().device().equals(device)) {
                throw new IdentityOperationException(409, "POS_DEVICE_SESSION_ALREADY_BOUND");
            }
        } else {
            store.bind(scope, family, device);
        }
        recheck(scope, "POST", path);
        return selected;
    }

    @Transactional
    public PosDeviceApi.Context current(String authorization) {
        var scope = scope(authorization, "GET", "/api/v1/auth/pos-devices/current");
        var family = store.family(scope);
        var binding = store.binding(scope, family.sessionId());
        if (binding.isEmpty()) {
            return new PosDeviceApi.Context(scope.actor(), scope.tenant(), scope.branch(), null);
        }
        verifyBinding(scope, binding.get());
        var device =
                store.find(scope, binding.get().device(), false)
                        .filter(d -> "ACTIVE".equals(d.status()))
                        .orElseThrow(
                                () -> new IdentityOperationException(401, "POS_DEVICE_REVOKED"));
        return new PosDeviceApi.Context(scope.actor(), scope.tenant(), scope.branch(), device);
    }

    private static void verifyBinding(PosDeviceApi.Scope scope, PosDeviceStore.Binding binding) {
        if (!binding.actor().equals(scope.actor())
                || !binding.tenant().equals(scope.tenant())
                || !binding.branch().equals(scope.branch())) {
            throw new IdentityOperationException(403, "POS_DEVICE_BINDING_SCOPE_FORBIDDEN");
        }
    }

    PosDeviceApi.Scope scope(String authorization, String method, String path) {
        return verifiedScope(authorization, method, path, Set.of("OWNER", "MANAGER", "CASHIER"));
    }

    PosDeviceApi.Scope sessionPolicyReader(String authorization) {
        return verifiedScope(authorization, "GET", StaffSessionPolicy.PATH,
                Set.of("OWNER", "MANAGER", "CASHIER", "WAITER", "KITCHEN", "STOREKEEPER"));
    }

    private PosDeviceApi.Scope verifiedScope(String authorization, String method, String path, Set<String> roles) {
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw new IdentityOperationException(401, "POS_DEVICE_IDENTITY_INVALID");
        }
        String token = authorization.substring(7).trim();
        verification.verify(token, method, path, "AUTH");
        final PosDeviceApi.Scope scope;
        try {
            var c = SignedJWT.parse(token).getJWTClaimsSet();
            String role = c.getStringClaim("role");
            if (!"STAFF".equals(c.getStringClaim("access_profile"))
                    || !roles.contains(role)
                    || Boolean.TRUE.equals(c.getBooleanClaim("is_support_access"))
                    || Boolean.TRUE.equals(c.getBooleanClaim("is_platform_admin"))) {
                throw new IdentityOperationException(403, "POS_DEVICE_PROFILE_FORBIDDEN");
            }
            scope =
                    new PosDeviceApi.Scope(
                            UUID.fromString(c.getSubject()),
                            UUID.fromString(c.getStringClaim("tenant_id")),
                            UUID.fromString(c.getStringClaim("branch_id")),
                            role,
                            AccessVerificationService.digest(c.getIssuer() + "\n" + c.getJWTID()),
                            c.getExpirationTime().toInstant(),
                            token);
        } catch (IdentityOperationException denied) {
            throw denied;
        } catch (Exception invalid) {
            throw new IdentityOperationException(401, "POS_DEVICE_IDENTITY_INVALID");
        }
        store.prepare(scope);
        return scope;
    }

    private void recheck(PosDeviceApi.Scope scope, String method, String path) {
        verification.verify(scope.token(), method, path, "AUTH");
    }

    private static void management(PosDeviceApi.Scope scope) {
        if (!Set.of("OWNER", "MANAGER").contains(scope.role())) {
            throw new IdentityOperationException(403, "POS_DEVICE_MANAGEMENT_FORBIDDEN");
        }
    }
}
