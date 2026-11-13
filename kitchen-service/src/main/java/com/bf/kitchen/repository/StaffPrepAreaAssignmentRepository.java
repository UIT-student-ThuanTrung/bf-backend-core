package com.bf.kitchen.repository;

import com.bf.kitchen.entity.StaffPrepAreaAssignment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface StaffPrepAreaAssignmentRepository extends JpaRepository<StaffPrepAreaAssignment, UUID> {

    List<StaffPrepAreaAssignment> findByBranchIdAndUserId(UUID branchId, UUID userId);

    List<StaffPrepAreaAssignment> findByBranchIdAndPrepAreaId(UUID branchId, UUID prepAreaId);

    void deleteByBranchIdAndUserId(UUID branchId, UUID userId);

    void deleteByBranchIdAndPrepAreaId(UUID branchId, UUID prepAreaId);

    boolean existsByBranchIdAndUserIdAndPrepAreaId(UUID branchId, UUID userId, UUID prepAreaId);
}
