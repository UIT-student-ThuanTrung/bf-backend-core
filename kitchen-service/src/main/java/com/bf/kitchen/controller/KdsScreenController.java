package com.bf.kitchen.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.multitenancy.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/kitchen/kds-screens")
@PreAuthorize("hasAnyRole('OWNER','MANAGER')")
public class KdsScreenController {
    private final JdbcTemplate jdbc;

    public KdsScreenController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record RegisterScreen(String displayName, UUID branchId) {}

    public record KdsScreen(UUID id, UUID tenantId, UUID branchId, String displayName) {}

    @GetMapping
    @Transactional(readOnly = true)
    public ApiResponse<List<KdsScreen>> listKdsScreens() {
        UUID tenant = TenantContextHolder.requireTenantId();
        UUID branch = TenantContextHolder.requireBranchId();
        return ApiResponse.success(jdbc.query(
                """
                select id, display_name from kds_screens
                where tenant_id=? and branch_id=? order by lower(display_name), id
                """,
                (row, index) -> new KdsScreen(row.getObject(1, UUID.class), tenant, branch, row.getString(2)),
                tenant, branch), "KDS screens");
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public ResponseEntity<ApiResponse<KdsScreen>> registerKdsScreen(@RequestBody RegisterScreen input) {
        UUID tenant = TenantContextHolder.requireTenantId();
        UUID branch = TenantContextHolder.requireBranchId();
        String name = input.displayName() == null ? "" : input.displayName().strip();
        if (!branch.equals(input.branchId()) || name.isBlank() || name.length() > 80
                || name.chars().anyMatch(Character::isISOControl)) {
            throw new BadRequestException("Invalid screen name or branch");
        }
        // Version 8 distinguishes directory references from legacy external device identifiers.
        UUID source = UUID.randomUUID();
        UUID id = new UUID((source.getMostSignificantBits() & ~0xf000L) | 0x8000L, source.getLeastSignificantBits());
        if (jdbc.update("""
                insert into kds_screens (id, tenant_id, branch_id, display_name)
                values (?, ?, ?, ?) on conflict do nothing
                """, id, tenant, branch, name) != 1) {
            throw new DuplicateResourceException("Screen name already registered");
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(new KdsScreen(id, tenant, branch, name), "Screen registered"));
    }
}
