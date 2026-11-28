package com.bf.table.repository;

import com.bf.table.entity.DiningTable;
import com.bf.table.entity.enums.TableStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface DiningTableRepository extends JpaRepository<DiningTable, UUID> {

    List<DiningTable> findByBranchIdAndIsActiveTrue(UUID branchId);

    List<DiningTable> findByBranchIdAndAreaIdAndIsActiveTrue(UUID branchId, UUID areaId);

    List<DiningTable> findByBranchIdAndAreaId(UUID branchId, UUID areaId);

    Optional<DiningTable> findByIdAndBranchId(UUID id, UUID branchId);

    Optional<DiningTable> findByIdAndTenantIdAndBranchId(UUID id, UUID tenantId, UUID branchId);

    boolean existsByBranchIdAndTableCode(UUID branchId, String tableCode);

    boolean existsByBranchIdAndAreaIdAndStatusNotAndIsActiveTrue(UUID branchId, UUID areaId, TableStatus status);
}
