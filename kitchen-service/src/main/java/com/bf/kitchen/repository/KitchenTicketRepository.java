package com.bf.kitchen.repository;

import com.bf.kitchen.entity.KitchenTicket;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface KitchenTicketRepository extends JpaRepository<KitchenTicket, UUID> {
    Optional<KitchenTicket> findByTicketIdAndTenantId(UUID ticketId, UUID tenantId);
    Optional<KitchenTicket> findByTicketIdAndTenantIdAndBranchId(UUID ticketId, UUID tenantId, UUID branchId);
    List<KitchenTicket> findByTenantIdAndBranchIdAndPrepAreaIdAndStatus(UUID tenantId, UUID branchId, UUID prepAreaId, String status);
    List<KitchenTicket> findByTenantIdAndBranchIdAndOrderId(UUID tenantId, UUID branchId, UUID orderId);
    List<KitchenTicket> findByTenantIdAndBranchIdOrderByCreatedAtAsc(UUID tenantId, UUID branchId);
    List<KitchenTicket> findByTenantIdAndBranchIdAndPrepAreaIdOrderByCreatedAtAsc(UUID tenantId, UUID branchId, UUID prepAreaId);
    List<KitchenTicket> findByTenantIdAndBranchIdAndStatusInOrderByCreatedAtAsc(UUID tenantId, UUID branchId, Collection<String> statuses);
    List<KitchenTicket> findByTenantIdAndBranchIdAndPrepAreaIdAndStatusInOrderByCreatedAtAsc(UUID tenantId, UUID branchId, UUID prepAreaId, Collection<String> statuses);
}
