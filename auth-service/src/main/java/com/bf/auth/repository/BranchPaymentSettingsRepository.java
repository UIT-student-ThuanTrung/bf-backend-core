package com.bf.auth.repository;

import com.bf.auth.entity.BranchPaymentSettings;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface BranchPaymentSettingsRepository extends JpaRepository<BranchPaymentSettings, UUID> {

    Optional<BranchPaymentSettings> findByTenantIdAndBranchId(UUID tenantId, UUID branchId);

    @Modifying
    @Query(value = """
            INSERT INTO branch_payment_settings_audit
                (tenant_id, branch_id, actor_id, changed_fields, changed_at)
            VALUES (:tenantId, :branchId, :actorId, :changedFields, :changedAt)
            """, nativeQuery = true)
    void insertAudit(UUID tenantId, UUID branchId, UUID actorId, String changedFields, Instant changedAt);
}
