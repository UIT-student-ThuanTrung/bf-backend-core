package com.bf.inventory.service;

import com.bf.inventory.production.PurchaseLots;
import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryModels.Ingredient;
import com.bf.inventory.dto.request.SaleConsumptionReversalRequest;
import com.bf.inventory.production.ProductionModels.Document;
import com.bf.inventory.production.ProductionModels.Line;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class SaleConsumptionReversalService {

    private final InventoryRepository repo;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    public SaleConsumptionReversalService(InventoryRepository repo) {
        this.repo = repo;
    }

    public Document reverseSale(InventoryIdentity who, SaleConsumptionReversalRequest request) {
        if (who == null || !"ORDER".equals(who.role()) || who.branchId() == null || who.userId() == null) {
            throw new InventoryException(403, "Only authenticated Order may reverse sale consumption");
        }
        repo.scope(who);
        repo.lockBranch(who);
        lockKey(who, request.sourcePartId());

        String fingerprint = hash(List.of("SALE_VOID", request.sourcePartId(), request.reason()));
        Document priorByKey = existingReversal(who, request.operationKey(), fingerprint);
        if (priorByKey != null) {
            return priorByKey;
        }

        List<UUID> priorBySource = repo.jdbc().query(
                "select reversal_document_id from sale_consumption_reversals"
                        + " where tenant_id=? and branch_id=? and source_part_id=?",
                (r, n) -> r.getObject(1, UUID.class),
                who.tenantId(),
                who.branchId(),
                request.sourcePartId());
        if (!priorBySource.isEmpty()) {
            return documentRow(who, priorBySource.getFirst());
        }

        if (repo.hasOrderConsumptionStream(who)) {
            throw new InventoryException(409, "SEQUENCED_SOURCE_REQUIRED",
                    "Legacy reversal is disabled for a branch with an enrolled Order stream");
        }

        List<UUID> saleDocs = repo.jdbc().query(
                "select document_id from inventory_processing_documents"
                        + " where tenant_id=? and branch_id=? and operation='SALE' and operation_key=?",
                (r, n) -> r.getObject(1, UUID.class),
                who.tenantId(),
                who.branchId(),
                request.sourcePartId());
        if (saleDocs.isEmpty()) {
            throw new InventoryException(
                    404, "SALE_CONSUMPTION_NOT_FOUND", "Sale consumption document not found");
        }

        UUID saleDocumentId = saleDocs.getFirst();
        Document original = documentRow(who, saleDocumentId);
        Map<UUID, Ingredient> materials = lockMaterials(
                who, original.lines().stream().map(Line::ingredientId).toList());

        UUID reversalId = UUID.randomUUID();
        Instant now = Instant.now();
        repo.jdbc().update(
                "insert into inventory_processing_documents"
                        + " (document_id, tenant_id, branch_id, operation, operation_key, fingerprint,"
                        + " payload, occurred_at, created_by, abnormal_loss, reason)"
                        + " values (?, ?, ?, 'REVERSAL', ?, ?, ?, ?, ?, 0, ?)",
                reversalId,
                who.tenantId(),
                who.branchId(),
                request.operationKey(),
                fingerprint,
                encode(request),
                Timestamp.from(now),
                who.userId(),
                request.reason());

        for (Line line : original.lines()) {
            postRestoreLine(
                    who,
                    reversalId,
                    materials.get(line.ingredientId()),
                    line.quantity().negate(),
                    line.unitCost());
        }

        PurchaseLots.restore(repo.jdbc(), who, saleDocumentId);
        List<Map.Entry<UUID, BigDecimal>> allocations = repo.jdbc().query(
                "select a.lot_id, a.quantity from production_allocations a"
                        + " join inventory_processing_lines l"
                        + " on l.tenant_id=a.tenant_id and l.branch_id=a.branch_id and l.line_id=a.line_id"
                        + " where l.tenant_id=? and l.branch_id=? and l.document_id=?",
                (r, n) -> Map.entry(r.getObject(1, UUID.class), r.getBigDecimal(2)),
                who.tenantId(),
                who.branchId(),
                saleDocumentId);
        for (Map.Entry<UUID, BigDecimal> allocation : allocations) {
            repo.jdbc().update(
                    "update production_lots set remaining_quantity=remaining_quantity+?"
                            + " where tenant_id=? and branch_id=? and lot_id=?",
                    allocation.getValue(),
                    who.tenantId(),
                    who.branchId(),
                    allocation.getKey());
        }

        repo.jdbc().update(
                "update production_deficits set outstanding_quantity=0"
                        + " where tenant_id=? and branch_id=? and line_id in ("
                        + " select line_id from inventory_processing_lines"
                        + " where tenant_id=? and branch_id=? and document_id=?)",
                who.tenantId(),
                who.branchId(),
                who.tenantId(),
                who.branchId(),
                saleDocumentId);

        repo.jdbc().update(
                "insert into sale_consumption_reversals"
                        + " (source_part_id, tenant_id, branch_id, sale_document_id, reversal_document_id)"
                        + " values (?, ?, ?, ?, ?)",
                request.sourcePartId(),
                who.tenantId(),
                who.branchId(),
                saleDocumentId,
                reversalId);

        return documentRow(who, reversalId);
    }

    private void lockKey(InventoryIdentity who, UUID key) {
        repo.jdbc().queryForObject(
                "select pg_advisory_xact_lock(hashtextextended(?,0))",
                Object.class,
                who.tenantId() + ":" + who.branchId() + ":SALE_REVERSAL:" + key);
    }

    private Map<UUID, Ingredient> lockMaterials(InventoryIdentity who, Collection<UUID> ids) {
        Map<UUID, Ingredient> result = new LinkedHashMap<>();
        ids.stream()
                .distinct()
                .sorted(Comparator.comparing(UUID::toString))
                .forEach(id -> result.put(id, repo.get(who.tenantId(), id, true)));
        return result;
    }

    private Document existingReversal(InventoryIdentity who, UUID operationKey, String fingerprint) {
        var prior = repo.jdbc().query(
                "select document_id, fingerprint from inventory_processing_documents"
                        + " where tenant_id=? and branch_id=? and operation='REVERSAL' and operation_key=?",
                (r, n) -> Map.entry(r.getObject(1, UUID.class), r.getString(2)),
                who.tenantId(),
                who.branchId(),
                operationKey);
        if (prior.isEmpty()) {
            return null;
        }
        if (!prior.getFirst().getValue().equals(fingerprint)) {
            throw new InventoryException(409, "Operation key reused with different content");
        }
        return documentRow(who, prior.getFirst().getKey());
    }

    private void postRestoreLine(
            InventoryIdentity who,
            UUID documentId,
            Ingredient material,
            BigDecimal quantity,
            BigDecimal unitCost) {
        UUID lineId = UUID.randomUUID();
        repo.jdbc().update(
                "insert into inventory_processing_lines"
                        + " (line_id, tenant_id, branch_id, document_id, ingredient_id, quantity, unit_cost)"
                        + " values (?, ?, ?, ?, ?, ?, ?)",
                lineId,
                who.tenantId(),
                who.branchId(),
                documentId,
                material.ingredientId(),
                quantity,
                unitCost);
        BigDecimal balance = repo.jdbc().queryForObject(
                "insert into stock_balances(tenant_id, branch_id, ingredient_id, quantity)"
                        + " values (?, ?, ?, ?)"
                        + " on conflict(tenant_id, branch_id, ingredient_id)"
                        + " do update set quantity=stock_balances.quantity+excluded.quantity"
                        + " returning quantity",
                BigDecimal.class,
                who.tenantId(),
                who.branchId(),
                material.ingredientId(),
                quantity);
        repo.jdbc().update(
                "insert into stock_movements"
                        + " (tenant_id, branch_id, ingredient_id, qty_change, balance_after,"
                        + " reason, ref_type, ref_id, cost_at_moment, created_by)"
                        + " values (?, ?, ?, ?, ?, 'SALE_VOID', 'PROCESS_LINE', ?, ?, ?)",
                who.tenantId(),
                who.branchId(),
                material.ingredientId(),
                quantity,
                balance,
                lineId,
                unitCost,
                who.userId());
    }

    private Document documentRow(InventoryIdentity who, UUID documentId) {
        var docs = repo.jdbc().query(
                "select * from inventory_processing_documents"
                        + " where tenant_id=? and branch_id=? and document_id=?",
                (r, n) -> new Document(
                        documentId,
                        r.getObject("tenant_id", UUID.class),
                        r.getObject("branch_id", UUID.class),
                        r.getString("operation"),
                        r.getTimestamp("occurred_at").toInstant(),
                        r.getString("payload"),
                        r.getBigDecimal("abnormal_loss"),
                        List.of()),
                who.tenantId(),
                who.branchId(),
                documentId);
        if (docs.isEmpty()) {
            throw new InventoryException(404, "Processing document not found");
        }
        Document doc = docs.getFirst();
        List<Line> lines = repo.jdbc().query(
                "select l.*, coalesce(c.unit_cost, l.unit_cost) as effective_cost,"
                        + " coalesce(f.outstanding_quantity, 0) as unallocated"
                        + " from inventory_processing_lines l"
                        + " left join production_cost_resolutions c"
                        + " on c.tenant_id=l.tenant_id and c.branch_id=l.branch_id and c.line_id=l.line_id"
                        + " left join production_deficits f"
                        + " on f.tenant_id=l.tenant_id and f.branch_id=l.branch_id and f.line_id=l.line_id"
                        + " where l.tenant_id=? and l.branch_id=? and l.document_id=?"
                        + " order by l.ingredient_id, l.line_id",
                (r, n) -> {
                    BigDecimal cost = r.getBigDecimal("effective_cost");
                    return new Line(
                            r.getObject("line_id", UUID.class),
                            r.getObject("ingredient_id", UUID.class),
                            r.getBigDecimal("quantity"),
                            cost,
                            cost == null ? "PENDING" : "KNOWN",
                            r.getBigDecimal("unallocated"));
                },
                who.tenantId(),
                who.branchId(),
                documentId);
        List<String> warnings = new ArrayList<>();
        if (lines.stream().anyMatch(l -> l.unitCost() == null)) {
            warnings.add("PENDING_COST: valuation requires reconciliation; not zero cost");
        }
        return new Document(
                documentId,
                doc.tenantId(),
                doc.branchId(),
                doc.operation(),
                doc.occurredAt(),
                doc.payload(),
                doc.abnormalLoss(),
                lines,
                warnings);
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String hash(Object value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(encode(value).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
