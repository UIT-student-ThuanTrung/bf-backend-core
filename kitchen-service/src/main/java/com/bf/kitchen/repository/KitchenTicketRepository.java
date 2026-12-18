package com.bf.kitchen.repository;

import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface KitchenTicketRepository extends JpaRepository<KitchenTicket, UUID> {

    // A billing transfer preserves the original kitchen order id. Resolve by immutable line.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select i from KitchenTicketItem i
            where i.tenantId=:tenant and i.branchId=:branch and i.orderId=:orderId and i.orderItemId=:line
            order by i.id
            """)
    List<KitchenTicketItem> lockCancellationParts(
            @Param("tenant") UUID tenant, @Param("branch") UUID branch,
            @Param("orderId") UUID orderId, @Param("line") UUID line);

    @Query("""
            select i.partId, i.status,
                (select count(h) from KitchenStatusHistory h
                 where h.tenantId=:tenant and h.branchId=:branch and h.ticketItem=i
                 and h.toStatus in :finished and h.toStatus <> i.status),
                i.ticket.id, i.ticket.prepArea.id, i.quantity,
                (select min(d.createdAt) from KitchenStatusHistory d
                 where d.tenantId=:tenant and d.branchId=:branch and d.ticketItem=i
                 and d.toStatus=:done and d.isUndo=false)
            from KitchenTicketItem i
            where i.tenantId=:tenant and i.branchId=:branch and i.orderItemId=:line
            order by i.partId
            """)
    List<Object[]> preparationFacts(
            @Param("tenant") UUID tenant,
            @Param("branch") UUID branch,
            @Param("line") UUID line,
            @Param("finished") Collection<KitchenItemStatus> finished, @Param("done") KitchenItemStatus done);

    Optional<KitchenTicket> findByIdAndTenantIdAndBranchId(UUID id, UUID tenantId, UUID branchId);

    @Query("select t from KitchenTicket t where t.tenantId=:tenant and t.branchId=:branch "
            + "and (:station is null or t.prepArea.id=:station) order by t.receivedAt asc")
    List<KitchenTicket> findScopedTickets(@Param("tenant") UUID tenant, @Param("branch") UUID branch,
            @Param("station") UUID station);

    @Query("select t from KitchenTicket t where t.tenantId=:tenant and t.branchId=:branch "
            + "and t.prepArea.id in :stations order by t.receivedAt asc")
    List<KitchenTicket> findByTenantIdAndBranchIdAndPrepAreaIdInOrderByReceivedAtAsc(
            @Param("tenant") UUID tenantId, @Param("branch") UUID branchId, @Param("stations") Collection<UUID> stations);

    Optional<KitchenTicket> findByIdAndBranchId(UUID id, UUID branchId);

    Optional<KitchenTicket> findByBranchIdAndEventId(UUID branchId, UUID eventId);

    boolean existsByBranchIdAndEventId(UUID branchId, UUID eventId);

    List<KitchenTicket> findByBranchIdAndPrepAreaIdAndStatusInOrderByReceivedAtAsc(
            UUID branchId, UUID prepAreaId, List<KitchenTicketStatus> statuses);

    List<KitchenTicket> findByBranchIdAndPrepAreaIdOrderByReceivedAtAsc(UUID branchId, UUID prepAreaId);

    List<KitchenTicket> findByBranchIdAndStatusInOrderByReceivedAtAsc(UUID branchId, List<KitchenTicketStatus> statuses);

    List<KitchenTicket> findByBranchIdAndOrderId(UUID branchId, UUID orderId);

    List<KitchenTicket> findByBranchIdAndOrderIdOrderByReceivedAtAsc(UUID branchId, UUID orderId);

    List<KitchenTicket> findByTenantIdAndBranchIdAndOrderId(UUID tenantId, UUID branchId, UUID orderId);

    @Query("SELECT t FROM KitchenTicket t WHERE t.branchId = :branchId " +
            "AND (:prepAreaId IS NULL OR t.prepArea.id = :prepAreaId) " +
            "AND (:statuses IS NULL OR t.status IN :statuses) " +
            "ORDER BY t.receivedAt ASC")
    List<KitchenTicket> findTicketsWithFilter(
            @Param("branchId") UUID branchId,
            @Param("prepAreaId") UUID prepAreaId,
            @Param("statuses") List<KitchenTicketStatus> statuses);

    @Query("SELECT t FROM KitchenTicket t WHERE t.branchId = :branchId " +
            "AND t.prepArea.id IN :prepAreaIds " +
            "AND (:statuses IS NULL OR t.status IN :statuses) " +
            "ORDER BY t.receivedAt ASC")
    List<KitchenTicket> findTicketsByPrepAreaIdsWithFilter(
            @Param("branchId") UUID branchId,
            @Param("prepAreaIds") List<UUID> prepAreaIds,
            @Param("statuses") List<KitchenTicketStatus> statuses);

    @Query("SELECT t FROM KitchenTicket t WHERE t.branchId = :branchId " +
            "AND t.prepArea.id = :prepAreaId " +
            "AND (t.status IN :activeStatuses OR t.hasUnacknowledgedAlert = TRUE) " +
            "ORDER BY t.receivedAt ASC")
    List<KitchenTicket> findActiveForStationSync(
            @Param("branchId") UUID branchId,
            @Param("prepAreaId") UUID prepAreaId,
            @Param("activeStatuses") List<KitchenTicketStatus> activeStatuses);
}
