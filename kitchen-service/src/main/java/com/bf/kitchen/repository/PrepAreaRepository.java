package com.bf.kitchen.repository;

import com.bf.kitchen.entity.PrepArea;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface PrepAreaRepository extends JpaRepository<PrepArea, UUID> {
    @Query(value = """
            select exists(select 1 from kds_screens where tenant_id=?1 and branch_id=?2 and id=?3)
            """, nativeQuery = true)
    boolean hasLocalScreen(UUID tenant, UUID branch, UUID screen);

    List<PrepArea> findByTenantIdAndBranchIdAndIsActiveTrue(UUID tenantId, UUID branchId);

    List<PrepArea> findByBranchIdAndIsActiveTrueOrderBySortOrderAsc(UUID branchId);

    List<PrepArea> findByBranchIdAndIsActiveTrue(UUID branchId);

    Optional<PrepArea> findByIdAndBranchId(UUID id, UUID branchId);

    List<PrepArea> findByBranchIdAndIdIn(UUID branchId, Collection<UUID> ids);

    Optional<PrepArea> findByBranchIdAndIsDefaultTrueAndIsActiveTrue(UUID branchId);

    List<PrepArea> findByBranchIdAndIsDefaultTrue(UUID branchId);

    boolean existsByBranchIdAndAreaCode(UUID branchId, String areaCode);

    boolean existsByBranchIdAndAreaCodeAndIdNot(UUID branchId, String areaCode, UUID id);
}
