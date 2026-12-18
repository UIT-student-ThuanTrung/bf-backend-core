package com.bf.kitchen.repository;

import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface KitchenTicketItemRepository extends JpaRepository<KitchenTicketItem, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<KitchenTicketItem> findForUndoByIdAndTenantIdAndBranchId(UUID id, UUID tenantId, UUID branchId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<KitchenTicketItem> findByIdAndTenantIdAndBranchId(UUID id, UUID tenantId, UUID branchId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<KitchenTicketItem> findForServingByTenantIdAndBranchIdAndTicketIdOrderById(
            UUID tenantId, UUID branchId, UUID ticketId);

    List<KitchenTicketItem> findByTenantIdAndBranchIdAndTicketId(UUID tenantId, UUID branchId, UUID ticketId);

    Optional<KitchenTicketItem> findByIdAndBranchId(UUID id, UUID branchId);

    List<KitchenTicketItem> findByBranchIdAndTicketId(UUID branchId, UUID ticketId);

    List<KitchenTicketItem> findByBranchIdAndOrderId(UUID branchId, UUID orderId);

    Optional<KitchenTicketItem> findByBranchIdAndOrderItemId(UUID branchId, UUID orderItemId);

    long countByTicketIdAndStatusNot(UUID ticketId, KitchenItemStatus status);
}
