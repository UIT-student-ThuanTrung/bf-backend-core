package com.bf.auth.service;

import com.bf.auth.entity.BranchPaymentSettings;
import com.bf.auth.repository.BranchPaymentSettingsRepository;
import com.bf.common.multitenancy.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BranchPaymentReader {
    private final BranchPaymentSettingsRepository settings;
    private final JdbcTemplate jdbc;

    @Transactional(readOnly = true)
    public Optional<BranchPaymentSettings> read(UUID tenant, UUID branch) {
        if (!TenantContextHolder.requireTenantId().equals(tenant)) {
            return Optional.empty();
        }
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            if ("PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) {
                try (var query = connection.prepareStatement(
                        "SELECT set_config('bf.payment_tenant',?,true),set_config('bf.payment_branch',?,true)")) {
                    query.setString(1, tenant.toString());
                    query.setString(2, branch.toString());
                    query.execute();
                }
            }
            return null;
        });
        return settings.findByTenantIdAndBranchId(tenant, branch);
    }
}
