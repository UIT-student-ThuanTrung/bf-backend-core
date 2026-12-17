package com.bf.catalog.repository;

import com.bf.catalog.entity.OptionItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface OptionItemRepository extends JpaRepository<OptionItem, UUID> {
    Optional<OptionItem> findByIdAndTenantId(UUID id, UUID tenantId);

    List<OptionItem> findByOptionGroupId(UUID optionGroupId);

    List<OptionItem> findByTenantIdAndOptionGroupIdInAndIsActiveTrueOrderBySortOrderAscIdAsc(
            UUID tenantId, Collection<UUID> groupIds);

    Optional<OptionItem> findByOptionGroupIdAndItemCode(UUID optionGroupId, String itemCode);

    List<OptionItem> findByTenantIdAndItemCode(UUID tenantId, String itemCode);

    boolean existsByTenantIdAndItemCode(UUID tenantId, String itemCode);

    List<OptionItem> findByIdInAndTenantId(Collection<UUID> ids, UUID tenantId);
}
