package com.bf.kitchen.repository;

import com.bf.kitchen.entity.StaffPrepAreaAssignment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
@Transactional
public interface StaffPrepAreaAssignmentRepository extends JpaRepository<StaffPrepAreaAssignment, UUID> {

    @Query("select a from StaffPrepAreaAssignment a join fetch a.prepArea p "
            + "where a.tenantId=:tenant and a.branchId=:branch and a.userId=:user")
    List<StaffPrepAreaAssignment> findByTenantIdAndBranchIdAndUserId(@Param("tenant") UUID tenant,
            @Param("branch") UUID branch, @Param("user") UUID user);

    List<StaffPrepAreaAssignment> findByBranchIdAndUserId(UUID branchId, UUID userId);

    List<StaffPrepAreaAssignment> findByBranchIdAndPrepAreaId(UUID branchId, UUID prepAreaId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM StaffPrepAreaAssignment s WHERE s.branchId = :branchId AND s.userId = :userId")
    void deleteByBranchIdAndUserId(@Param("branchId") UUID branchId, @Param("userId") UUID userId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM StaffPrepAreaAssignment s WHERE s.branchId = :branchId AND s.prepArea.id = :prepAreaId")
    void deleteByBranchIdAndPrepAreaId(@Param("branchId") UUID branchId, @Param("prepAreaId") UUID prepAreaId);

    boolean existsByBranchIdAndUserIdAndPrepAreaId(UUID branchId, UUID userId, UUID prepAreaId);
}
