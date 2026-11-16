package com.bf.kitchen.repository;

import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface KitchenTicketItemRepository extends JpaRepository<KitchenTicketItem, UUID> {

    Optional<KitchenTicketItem> findByIdAndBranchId(UUID id, UUID branchId);

    List<KitchenTicketItem> findByBranchIdAndTicketId(UUID branchId, UUID ticketId);

    List<KitchenTicketItem> findByBranchIdAndOrderId(UUID branchId, UUID orderId);

    Optional<KitchenTicketItem> findByBranchIdAndOrderItemId(UUID branchId, UUID orderItemId);

    long countByTicketIdAndStatusNot(UUID ticketId, KitchenItemStatus status);
}
