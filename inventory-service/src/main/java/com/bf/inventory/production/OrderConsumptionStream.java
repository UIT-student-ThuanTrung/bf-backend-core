package com.bf.inventory.production;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.production.ProductionModels.Consumption;
import com.bf.inventory.security.InventoryIdentity;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Journal for the single authenticated Order stream in an enrolled branch. Hold the branch lock. */
final class OrderConsumptionStream {
    private final JdbcTemplate jdbc;

    OrderConsumptionStream(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private record Stream(UUID epoch, long appliedThrough) {}

    private record Receipt(UUID epoch, long sequence, UUID event, UUID part, UUID document, String fingerprint) {}

    void check(InventoryIdentity scope, Consumption request, String fingerprint, UUID priorDocument) {
        if (request.hasSourceMetadata() && !request.sequenced()) {
            throw new InventoryException(400, "INVALID_SOURCE_METADATA", "Epoch, sequence and event ID are required");
        }
        var stream = jdbc.query("""
                select source_epoch,applied_through from inventory_order_consumption_streams
                where tenant_id=? and branch_id=?
                """, (row, index) -> new Stream(row.getObject(1, UUID.class), row.getLong(2)),
                scope.tenantId(), scope.branchId());
        if (!request.sequenced()) {
            if (stream.isEmpty()) {
                return;
            }
            var sequencedPart = jdbc.queryForObject("""
                    select exists(select 1 from inventory_order_consumption_receipts
                    where tenant_id=? and branch_id=? and source_part_id=?)
                    """, Boolean.class, scope.tenantId(), scope.branchId(), request.sourcePartId());
            if (priorDocument == null || Boolean.TRUE.equals(sequencedPart)) {
                throw conflict("SEQUENCED_SOURCE_REQUIRED", "Branch requires sequenced Order consumption");
            }
            return;
        }
        if (stream.isEmpty()) {
            throw conflict("SOURCE_UNCERTIFIED", "Order consumption stream is not enrolled");
        }
        var active = stream.getFirst();
        if (!active.epoch().equals(request.sourceEpoch())) {
            throw conflict("STALE_SOURCE_EPOCH", "Order consumption epoch is no longer current");
        }
        var receipts = jdbc.query("""
                select source_epoch,source_sequence,source_event_id,source_part_id,document_id,fingerprint
                from inventory_order_consumption_receipts
                where tenant_id=? and branch_id=?
                and (source_event_id=? or source_part_id=? or (source_epoch=? and source_sequence=?))
                """, (row, index) -> new Receipt(row.getObject(1, UUID.class), row.getLong(2),
                row.getObject(3, UUID.class), row.getObject(4, UUID.class), row.getObject(5, UUID.class), row.getString(6)),
                scope.tenantId(), scope.branchId(), request.sourceEventId(), request.sourcePartId(),
                request.sourceEpoch(), request.sourceSequence());
        if (!receipts.isEmpty()) {
            var expected = new Receipt(request.sourceEpoch(), request.sourceSequence(), request.sourceEventId(),
                    request.sourcePartId(), priorDocument, fingerprint);
            if (receipts.size() != 1 || !receipts.getFirst().equals(expected)) {
                throw conflict("STREAM_SLOT_CONFLICT", "Order consumption identity was reused with different content");
            }
            return;
        }
        if (priorDocument != null || request.sourceSequence() <= active.appliedThrough()) {
            throw conflict("STREAM_SLOT_CONFLICT", "Order consumption effect already exists without this receipt");
        }
        if (request.sourceSequence() - active.appliedThrough() != 1) {
            throw conflict("SOURCE_SEQUENCE_GAP", "An earlier Order consumption must be applied first");
        }
    }

    void recordApplied(InventoryIdentity scope, Consumption request, UUID document, String fingerprint) {
        if (!request.sequenced()) {
            return;
        }
        jdbc.update("""
                insert into inventory_order_consumption_receipts
                (tenant_id,branch_id,source_epoch,source_sequence,source_event_id,source_part_id,document_id,fingerprint)
                values (?,?,?,?,?,?,?,?)
                """, scope.tenantId(), scope.branchId(), request.sourceEpoch(), request.sourceSequence(),
                request.sourceEventId(), request.sourcePartId(), document, fingerprint);
        int changed = jdbc.update("""
                update inventory_order_consumption_streams set applied_through=?
                where tenant_id=? and branch_id=? and source_epoch=? and applied_through=?
                """, request.sourceSequence(), scope.tenantId(), scope.branchId(), request.sourceEpoch(),
                request.sourceSequence() - 1);
        if (changed != 1) {
            throw conflict("STREAM_SLOT_CONFLICT", "Order consumption prefix changed during posting");
        }
    }

    private static InventoryException conflict(String code, String message) {
        return new InventoryException(409, code, message);
    }
}
