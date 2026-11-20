package com.bf.catalog.repository;

import com.bf.catalog.entity.OptionItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface OptionItemRepository extends JpaRepository<OptionItem, UUID> {
    Optional<OptionItem> findByIdAndTenantId(UUID id, UUID tenantId);

    List<OptionItem> findByOptionGroupId(UUID optionGroupId);

    Optional<OptionItem> findByOptionGroupIdAndItemCode(UUID optionGroupId, String itemCode);

    List<OptionItem> findByTenantIdAndItemCode(UUID tenantId, String itemCode);

    boolean existsByTenantIdAndItemCode(UUID tenantId, String itemCode);

    List<OptionItem> findByIdInAndTenantId(java.util.Collection<UUID> ids, UUID tenantId);
}
