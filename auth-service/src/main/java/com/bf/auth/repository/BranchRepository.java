package com.bf.auth.repository;

import com.bf.auth.entity.Branch;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BranchRepository extends JpaRepository<Branch, UUID> {

    Optional<Branch> findByTenantIdAndIsDefaultTrue(UUID tenantId);

    Optional<Branch> findByTenantIdAndBranchCode(UUID tenantId, String branchCode);

    boolean existsByTenantIdAndBranchCodeIgnoreCase(UUID tenantId, String branchCode);

    Optional<Branch> findByIdAndTenantId(UUID id, UUID tenantId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Branch> findForUpdateByIdAndTenantId(UUID id, UUID tenantId);

    long countByTenantIdAndStatus(UUID tenantId, String status);

    List<Branch> findByTenantId(UUID tenantId);
}
