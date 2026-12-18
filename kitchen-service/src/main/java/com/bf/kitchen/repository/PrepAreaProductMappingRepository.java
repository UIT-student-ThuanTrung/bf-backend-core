package com.bf.kitchen.repository;

import com.bf.kitchen.entity.PrepAreaProductMapping;
import com.bf.kitchen.entity.enums.PrepTargetType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface PrepAreaProductMappingRepository extends JpaRepository<PrepAreaProductMapping, UUID> {

    @Query("select m from PrepAreaProductMapping m join fetch m.prepArea p "
            + "where m.tenantId=:tenant and m.branchId=:branch and p.tenantId=:tenant and p.branchId=:branch")
    List<PrepAreaProductMapping> findScopedMappings(@Param("tenant") UUID tenant, @Param("branch") UUID branch);

    List<PrepAreaProductMapping> findByBranchIdAndPrepAreaId(UUID branchId, UUID prepAreaId);

    Optional<PrepAreaProductMapping> findByBranchIdAndTargetTypeAndTargetId(
            UUID branchId, PrepTargetType targetType, UUID targetId);

    List<PrepAreaProductMapping> findByBranchId(UUID branchId);

    void deleteByBranchIdAndPrepAreaId(UUID branchId, UUID prepAreaId);

    void deleteByBranchIdAndId(UUID branchId, UUID id);
}
