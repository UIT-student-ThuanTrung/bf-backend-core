package com.bf.auth.device;

import com.bf.auth.exception.IdentityOperationException;
import com.bf.auth.service.AccessRevocationStore;
import com.bf.auth.service.RolePermission;
import com.bf.common.dto.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@RestController
public class RolePolicyController {
    private static final String PATH = "/api/v1/auth/role-permissions";
    private final PosDeviceService devices;
    private final AccessRevocationStore store;
    private final JdbcTemplate jdbc;

    public RolePolicyController(PosDeviceService devices, AccessRevocationStore store, JdbcTemplate jdbc) {
        this.devices = devices;
        this.store = store;
        this.jdbc = jdbc;
    }

    public record RoleSetting(@NotBlank String role, @NotNull RolePermission permission, @NotNull Boolean allowed) {}

    public record RoleMatrix(@NotNull UUID tenantId, @NotNull List<RoleSetting> settings) {}

    private PosDeviceApi.Scope owner(String token, String method) {
        var scope = devices.scope(token, method, PATH);
        if (!"OWNER".equals(scope.role())) {
            throw new IdentityOperationException(403, "OWNER_REQUIRED");
        }
        return scope;
    }

    private RoleMatrix matrix(UUID tenant) {
        var rows = new ArrayList<RoleSetting>();
        for (String role : List.of("CASHIER", "MANAGER", "STOREKEEPER", "KITCHEN")) {
            for (var permission : RolePermission.values()) {
                if (permission.supports(role)) {
                    rows.add(new RoleSetting(role, permission, store.allowed(tenant, role, permission)));
                }
            }
        }
        return new RoleMatrix(tenant, rows);
    }

    @GetMapping(PATH)
    @Transactional(readOnly = true)
    public ApiResponse<RoleMatrix> rolePermissions(@RequestHeader("Authorization") String token) {
        return ApiResponse.success(matrix(owner(token, "GET").tenant()));
    }

    @PutMapping(PATH)
    @Transactional
    public ApiResponse<RoleMatrix> changeRolePermission(
            @RequestHeader("Authorization") String token, @Valid @RequestBody RoleSetting change) {
        var actor = owner(token, "PUT");
        if (!change.permission().supports(change.role())) {
            throw new IdentityOperationException(403, "FIXED_ROLE_PROTECTED");
        }
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class, "role-policy:" + actor.tenant());
        boolean before = store.allowed(actor.tenant(), change.role(), change.permission());
        if (before != change.allowed()) {
            jdbc.update("INSERT INTO role_permission_changes "
                            + "(tenant_id,branch_id,actor_id,role_code,permission,previous_allowed,allowed) "
                            + "VALUES (?,?,?,?,?,?,?)",
                    actor.tenant(), actor.branch(), actor.actor(), change.role(),
                    change.permission().name(), before, change.allowed());
        }
        return ApiResponse.success(matrix(actor.tenant()));
    }
}
