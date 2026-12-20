package com.bf.kitchen.service;

import com.bf.kitchen.dto.request.RegisterScreen;
import com.bf.kitchen.dto.response.KdsScreen;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.multitenancy.TenantContextHolder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class KdsScreenService {
    private final JdbcTemplate jdbc;

    public KdsScreenService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<KdsScreen> listKdsScreens() {
        UUID tenant = TenantContextHolder.requireTenantId();
        UUID branch = TenantContextHolder.requireBranchId();
        return jdbc.query(
                """
                select id, display_name from kds_screens
                where tenant_id=? and branch_id=? order by lower(display_name), id
                """,
                (row, index) -> new KdsScreen(row.getObject(1, UUID.class), tenant, branch, row.getString(2)),
                tenant, branch);
    }

    @Transactional
    public KdsScreen registerKdsScreen(RegisterScreen input) {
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
        return new KdsScreen(id, tenant, branch, name);
    }
}
