package com.bf.kitchen.repository;

import com.bf.kitchen.entity.PrepAreaProductMapping;
import com.bf.kitchen.entity.enums.PrepTargetType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PrepAreaProductMappingRepository extends JpaRepository<PrepAreaProductMapping, UUID> {

    List<PrepAreaProductMapping> findByBranchIdAndPrepAreaId(UUID branchId, UUID prepAreaId);

    Optional<PrepAreaProductMapping> findByBranchIdAndTargetTypeAndTargetId(
            UUID branchId, PrepTargetType targetType, UUID targetId);

    List<PrepAreaProductMapping> findByBranchId(UUID branchId);

    void deleteByBranchIdAndPrepAreaId(UUID branchId, UUID prepAreaId);

    void deleteByBranchIdAndId(UUID branchId, UUID id);
}
