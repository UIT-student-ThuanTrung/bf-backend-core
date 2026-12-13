package com.bf.table.repository;

import com.bf.table.entity.Area;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AreaRepository extends JpaRepository<Area, UUID> {

    List<Area> findByBranchIdAndIsActiveTrueOrderBySortOrderAsc(UUID branchId);

    Optional<Area> findByIdAndBranchId(UUID id, UUID branchId);

    boolean existsByBranchIdAndAreaCode(UUID branchId, String areaCode);

    boolean existsByBranchIdAndAreaNameIgnoreCaseAndIsActiveTrue(UUID branchId, String areaName);

    boolean existsByBranchIdAndAreaNameIgnoreCaseAndIsActiveTrueAndIdNot(UUID branchId, String areaName, UUID id);
}
