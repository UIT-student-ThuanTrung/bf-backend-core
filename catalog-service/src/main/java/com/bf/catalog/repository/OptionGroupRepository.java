package com.bf.catalog.repository;

import com.bf.catalog.entity.OptionGroup;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface OptionGroupRepository extends JpaRepository<OptionGroup, UUID> {

    Optional<OptionGroup> findByTenantIdAndGroupCode(UUID tenantId, String groupCode);

    boolean existsByTenantIdAndGroupCode(UUID tenantId, String groupCode);
}
