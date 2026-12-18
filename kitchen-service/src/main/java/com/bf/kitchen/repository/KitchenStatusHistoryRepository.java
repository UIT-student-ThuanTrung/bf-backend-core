package com.bf.kitchen.repository;

import com.bf.kitchen.entity.KitchenStatusHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface KitchenStatusHistoryRepository extends JpaRepository<KitchenStatusHistory, UUID> {

    List<KitchenStatusHistory> findByBranchIdAndTicketItemIdOrderByCreatedAtDesc(UUID branchId, UUID ticketItemId);

    Optional<KitchenStatusHistory> findFirstByBranchIdAndTicketItemIdAndIsUndoFalseOrderByCreatedAtDesc(
            UUID branchId, UUID ticketItemId);
}
