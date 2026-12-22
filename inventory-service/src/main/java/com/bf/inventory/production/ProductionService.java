package com.bf.inventory.production;

import static com.bf.inventory.production.ProductionModels.ActualInput;
import static com.bf.inventory.production.ProductionModels.Batch;
import static com.bf.inventory.production.ProductionModels.Component;
import static com.bf.inventory.production.ProductionModels.ConfirmInput;
import static com.bf.inventory.production.ProductionModels.Consumption;
import static com.bf.inventory.production.ProductionModels.ConsumptionSnapshot;
import static com.bf.inventory.production.ProductionModels.Deficit;
import static com.bf.inventory.production.ProductionModels.Document;
import static com.bf.inventory.production.ProductionModels.DraftInput;
import static com.bf.inventory.production.ProductionModels.Line;
import static com.bf.inventory.production.ProductionModels.Lot;
import static com.bf.inventory.production.ProductionModels.RecipeSnapshot;
import static com.bf.inventory.production.ProductionModels.Reversal;
import static com.bf.inventory.production.ProductionModels.Waste;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryModels.Ingredient;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import com.bf.inventory.service.ReceiptValuation;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@Transactional
public class ProductionService {
    private final InventoryRepository repo;
    private final OrderConsumptionStream orderStream;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    public ProductionService(InventoryRepository repo) {
        this.repo = repo;
        this.orderStream = new OrderConsumptionStream(repo.jdbc());
    }

    private void scope(InventoryIdentity w, boolean write) {
        if (w == null || w.branchId() == null || w.userId() == null) {
            throw error(403, "Verified tenant/branch/user required");
        }
        if (!(write
                        ? Set.of("OWNER", "MANAGER")
                        : Set.of("OWNER", "MANAGER", "STOREKEEPER", "KITCHEN"))
                .contains(w.role())) {
            throw error(403, "Production access denied");
        }
        repo.scope(w);
        if (write) {
            repo.lockBranch(w);
        }
    }

    private void key(InventoryIdentity w, String type, UUID key) {
        repo.jdbc()
                .queryForObject(
                        "select pg_advisory_xact_lock(hashtextextended(?,0))",
                        Object.class,
                        w.tenantId() + ":" + w.branchId() + ":" + type + ":" + key);
    }

    private Map<UUID, Ingredient> lock(InventoryIdentity w, Collection<UUID> ids) {
        var result = new LinkedHashMap<UUID, Ingredient>();
        ids.stream()
                .distinct()
                .sorted(Comparator.comparing(UUID::toString))
                .forEach(id -> result.put(id, repo.get(w.tenantId(), id, true)));
        return result;
    }

    public Batch create(InventoryIdentity w, DraftInput request, RecipeSnapshot recipe) {
        scope(w, true);
        key(w, "BATCH", request.batchId());
        quantity(request.plannedOutput(), false);
        var prior =
                repo.jdbc()
                        .queryForList(
                                "select batch_id from production_batches where tenant_id=? and branch_id=? and batch_id=?",
                                w.tenantId(),
                                w.branchId(),
                                request.batchId());
        if (!prior.isEmpty()) {
            var old = batch(w, request.batchId());
            if (!old.recipe().recipeId().equals(request.recipeId())
                    || old.plannedOutput().compareTo(request.plannedOutput()) != 0) {
                throw error(409, "Batch ID reused with different content");
            }
            return old;
        }
        if (recipe == null
                || !request.recipeId().equals(recipe.recipeId())
                || recipe.components() == null
                || recipe.components().isEmpty()) {
            throw error(503, "Invalid recipe snapshot");
        }
        var out = repo.get(w.tenantId(), recipe.ingredientId(), true);
        if (!out.isActive()
                || !out.kind().equals("SEMI_FINISHED")
                || !out.baseUnit().equals(recipe.outputUnit())) {
            throw error(
                    409,
                    "Production output is not an active semi-finished ingredient in its base unit");
        }
        if (recipe.components().stream().map(Component::ingredientId).distinct().count()
                        != recipe.components().size()
                || recipe.components().stream()
                        .anyMatch(c -> c.ingredientId().equals(out.ingredientId()))) {
            throw error(409, "Invalid cyclic/duplicate production input");
        }
        repo.jdbc()
                .update(
                        "insert into production_batches(batch_id,tenant_id,branch_id,recipe_id,ingredient_id,"
                                + "planned_output,recipe_snapshot,created_by) values (?,?,?,?,?,?,?,?)",
                        request.batchId(),
                        w.tenantId(),
                        w.branchId(),
                        request.recipeId(),
                        out.ingredientId(),
                        request.plannedOutput(),
                        encode(recipe),
                        w.userId());
        return batch(w, request.batchId());
    }

    public Batch batch(InventoryIdentity w, UUID id) {
        scope(w, false);
        return batchRow(w, id, false);
    }

    private Batch batchRow(InventoryIdentity w, UUID id, boolean forUpdate) {
        var list =
                repo.jdbc()
                        .query(
                                "select * from production_batches where tenant_id=? and branch_id=? and batch_id=?"
                                        + (forUpdate ? " for update" : ""),
                                (r, n) ->
                                        new Batch(
                                                id,
                                                r.getObject("tenant_id", UUID.class),
                                                r.getObject("branch_id", UUID.class),
                                                r.getObject("ingredient_id", UUID.class),
                                                r.getString("status"),
                                                r.getLong("version"),
                                                r.getBigDecimal("planned_output"),
                                                decode(
                                                        r.getString("recipe_snapshot"),
                                                        RecipeSnapshot.class)),
                                w.tenantId(),
                                w.branchId(),
                                id);
        if (list.isEmpty()) {
            throw error(404, "Production batch not found");
        }
        return list.getFirst();
    }

    public void cancel(InventoryIdentity w, UUID id, String match) {
        scope(w, true);
        var b = batchRow(w, id, true);
        match(b, match);
        if (!b.status().equals("DRAFT")) {
            throw error(409, "Only a draft can be cancelled without stock effects");
        }
        repo.jdbc()
                .update(
                        "update production_batches set status='CANCELLED',version=version+1 where batch_id=? and "
                                + "tenant_id=? and branch_id=?",
                        id,
                        w.tenantId(),
                        w.branchId());
    }

    public Document confirm(InventoryIdentity w, UUID id, String match, ConfirmInput request) {
        scope(w, true);
        key(w, "PRODUCTION", request.confirmKey());
        var inputs =
                request.inputs().stream()
                        .sorted(Comparator.comparing(i -> i.ingredientId().toString()))
                        .toList();
        String fingerprint =
                hash(
                        Arrays.asList(
                                id,
                                request.actualOutput().stripTrailingZeros().toPlainString(),
                                request.producedAt(),
                                request.expiresAt(),
                                request.abnormalLoss().stripTrailingZeros().toPlainString(),
                                request.reason(),
                                inputs.stream()
                                        .map(
                                                i ->
                                                        List.of(
                                                                i.ingredientId(),
                                                                i.quantity()
                                                                        .stripTrailingZeros()
                                                                        .toPlainString(),
                                                                i.baseUnit()))
                                        .toList()));
        var prior = existing(w, "PRODUCTION", request.confirmKey(), fingerprint);
        if (prior != null) {
            return prior;
        }
        var b = batchRow(w, id, true);
        match(b, match);
        if (!b.status().equals("DRAFT")) {
            throw error(409, "Production batch already finalized");
        }
        quantity(request.actualOutput(), true);
        if (request.producedAt().isAfter(Instant.now())
                || request.producedAt().isBefore(b.recipe().effectiveFrom())
                || !request.expiresAt().isAfter(request.producedAt())) {
            throw error(400, "Invalid production/expiry time or recipe not yet effective");
        }
        var ids = new ArrayList<>(inputs.stream().map(ActualInput::ingredientId).toList());
        ids.add(b.ingredientId());
        var materials = lock(w, ids);
        var output = materials.get(b.ingredientId());
        if (!output.isActive()
                || request.expiresAt()
                        .isAfter(
                                request.producedAt()
                                        .plusSeconds(output.shelfLifeMinutes() * 60L))) {
            throw error(409, "Output inactive or expiry exceeds configured shelf life");
        }
        var expected =
                b.recipe().components().stream()
                        .collect(Collectors.toMap(Component::ingredientId, c -> c));
        if (inputs.stream().map(ActualInput::ingredientId).distinct().count() != inputs.size()
                || !expected.keySet()
                        .equals(
                                new HashSet<>(
                                        inputs.stream().map(ActualInput::ingredientId).toList()))) {
            throw error(400, "Actual inputs must exactly identify recipe inputs");
        }
        if (inputs.stream().noneMatch(i -> i.quantity().signum() > 0)) {
            throw error(400, "A production posting requires actual input consumption");
        }
        BigDecimal total = BigDecimal.ZERO;
        boolean known = true;
        for (var i : inputs) {
            quantity(i.quantity(), true);
            var material = materials.get(i.ingredientId());
            if (!material.isActive()
                    || !material.baseUnit().equals(i.baseUnit())
                    || !material.baseUnit().equals(expected.get(i.ingredientId()).baseUnit())) {
                throw error(409, "Input inactive or unit changed");
            }
            if (i.quantity().signum() > 0) {
                BigDecimal cost = cost(w, material);
                known &= cost != null;
                if (cost != null) {
                    total = total.add(i.quantity().multiply(cost));
                }
            }
        }
        if (request.abnormalLoss().signum() < 0
                || (known && request.abnormalLoss().compareTo(total) > 0)) {
            throw error(400, "Abnormal loss exceeds input value");
        }
        repo.rejectHistoricalStocktakeChange(w, ids, request.producedAt());
        insertDocument(
                w,
                id,
                "PRODUCTION",
                request.confirmKey(),
                fingerprint,
                encode(Arrays.asList(b, request)),
                request.producedAt(),
                request.abnormalLoss(),
                request.reason());
        for (var i : inputs) {
            if (i.quantity().signum() > 0) {
                postLine(
                        w,
                        id,
                        materials.get(i.ingredientId()),
                        i.quantity().negate(),
                        cost(w, materials.get(i.ingredientId())),
                        "PRODUCTION",
                        request.producedAt(),
                        true);
            }
        }
        if (request.actualOutput().signum() > 0) {
            BigDecimal unitCost =
                    known
                            ? total.subtract(request.abnormalLoss())
                                    .divide(request.actualOutput(), 2, RoundingMode.HALF_UP)
                            : null;
            UUID line =
                    postLine(
                            w,
                            id,
                            output,
                            request.actualOutput(),
                            unitCost,
                            "PRODUCTION",
                            request.producedAt(),
                            false);
            UUID lot = UUID.randomUUID();
            repo.jdbc()
                    .update(
                            "insert into production_lots(lot_id,tenant_id,branch_id,ingredient_id,batch_id,"
                                    + "output_line_id,produced_at,expires_at,received_quantity,remaining_quantity) values (?,?,?,?,"
                                    + "?,?,?,?,?,?)",
                            lot,
                            w.tenantId(),
                            w.branchId(),
                            output.ingredientId(),
                            id,
                            line,
                            Timestamp.from(request.producedAt()),
                            Timestamp.from(request.expiresAt()),
                            request.actualOutput(),
                            request.actualOutput());
            if (unitCost != null) {
                acquire(
                        w,
                        output,
                        id,
                        request.actualOutput(),
                        total.subtract(request.abnormalLoss()));
            }
            reconcileLocked(w, output.ingredientId());
        }
        repo.jdbc()
                .update(
                        "update production_batches set status='POSTED',version=version+1 where tenant_id=? and branch_id=? and batch_id=?",
                        w.tenantId(),
                        w.branchId(),
                        id);
        return documentRow(w, id);
    }

    public Document consume(
            InventoryIdentity w, Consumption request, ConsumptionSnapshot snapshot) {
        if (w == null || !"ORDER".equals(w.role()) || w.branchId() == null || w.userId() == null) {
            throw error(403, "Only authenticated Order may post consumption");
        }
        repo.scope(w);
        repo.lockBranch(w);
        key(w, "SALE", request.sourcePartId());
        String fingerprint = consumptionFingerprint(request);
        var prior = existing(w, "SALE", request.sourcePartId(), fingerprint);
        orderStream.check(w, request, fingerprint, prior == null ? null : prior.documentId());
        if (prior != null) {
            return prior;
        }
        if (repo.jdbc()
                .queryForObject(
                        "select exists(select 1 from inventory_only_certifications where tenant_id=? and branch_id=?)",
                        Boolean.class,
                        w.tenantId(),
                        w.branchId())) {
            throw new InventoryException(
                    409,
                    "LEGACY_SOURCE_UNCERTIFIED",
                    "Legacy consumption is disabled in a certified Inventory-only scope; source protocol cutover is required");
        }
        if (Boolean.TRUE.equals(repo.jdbc().queryForObject(
                "select exists(select 1 from inventory_processing_documents where tenant_id=? and branch_id=? "
                        + "and operation='WASTE' and operation_key=?)",
                Boolean.class, w.tenantId(), w.branchId(), request.sourcePartId()))) {
            throw error(409, "Cancelled part already recorded as waste");
        }
        if (request.occurredAt().isAfter(Instant.now())) {
            throw error(400, "Future consumption is not allowed");
        }
        var materials =
                lock(w, snapshot.components().stream().map(Component::ingredientId).toList());
        UUID id = UUID.randomUUID();
        insertDocument(
                w,
                id,
                "SALE",
                request.sourcePartId(),
                fingerprint,
                snapshot.payload(),
                request.occurredAt(),
                BigDecimal.ZERO,
                request.trigger().name());
        for (var component : snapshot.components()) {
            var material = materials.get(component.ingredientId());
            if (!material.baseUnit().equals(component.baseUnit())) {
                throw error(409, "Consumption snapshot stock unit changed");
            }
            BigDecimal q = component.quantity().setScale(3, RoundingMode.HALF_UP);
            quantity(q, true);
            if (q.signum() > 0) {
                postLine(
                        w,
                        id,
                        material,
                        q.negate(),
                        cost(w, material),
                        "SALE",
                        request.occurredAt(),
                        true);
            }
        }
        orderStream.recordApplied(w, request, id, fingerprint);
        return documentRow(w, id);
    }

    public Document refundWaste(InventoryIdentity w, ProductionModels.RefundWaste request) {
        if (w == null || !"ORDER".equals(w.role()) || w.branchId() == null || w.userId() == null) {
            throw error(403, "Order identity required");
        }
        repo.scope(w);
        repo.lockBranch(w);
        var part = request.sourcePartId();
        key(w, "WASTE", part);
        String fingerprint = hash(List.of("REFUND", w.userId(), request));
        var prior = existing(w, "WASTE", part, fingerprint);
        if (prior != null) {
            return prior;
        }
        var sales = repo.jdbc().query(
                "select document_id from inventory_processing_documents where tenant_id=? and branch_id=? "
                        + "and operation='SALE' and operation_key=? and reason='DONE'",
                (r, n) -> r.getObject(1, UUID.class), w.tenantId(), w.branchId(), part);
        if (sales.size() != 1) {
            throw error(409, "Completed sale required for refund waste");
        }
        UUID doc = UUID.randomUUID();
        insertDocument(w, doc, "WASTE", part, fingerprint,
                encode(Map.of("refund", request, "saleDocuments", sales)), Instant.now(), BigDecimal.ZERO, "REFUND");
        return documentRow(w, doc);
    }

    public Document cancellationWaste(InventoryIdentity w, ProductionModels.CancellationWaste request) {
        if (w == null || !"ORDER".equals(w.role()) || w.branchId() == null || w.userId() == null
                || w.userId().equals(request.reviewer())) {
            throw error(403, "Approved Order change required");
        }
        repo.scope(w);
        repo.lockBranch(w);
        var part = request.sourcePartId();
        key(w, "WASTE", part);
        String fingerprint = hash(List.of(w.userId(), request));
        var prior = existing(w, "WASTE", part, fingerprint);
        if (prior != null) {
            return prior;
        }
        var sales = repo.jdbc().query(
                "select document_id from inventory_processing_documents where tenant_id=? and branch_id=? "
                        + "and operation='SALE' and operation_key=?",
                (r, n) -> r.getObject(1, UUID.class), w.tenantId(), w.branchId(), part);
        if (request.referenceOnly() != !sales.isEmpty() || (request.referenceOnly() && !request.used().isEmpty())) {
            throw error(409, "Consumption reference mismatch");
        }
        var ids = request.used().stream().map(ProductionModels.UsedIngredient::ingredientId).distinct().toList();
        if (ids.size() != request.used().size()) {
            throw error(400, "Duplicate ingredient");
        }
        UUID doc = UUID.randomUUID();
        Instant at = Instant.now();
        insertDocument(w, doc, "WASTE", part, fingerprint,
                encode(Map.of("cancellation", request, "saleDocuments", sales)), at, BigDecimal.ZERO, request.reason());
        if (!ids.isEmpty()) {
            var materials = lock(w, ids);
            for (var used : request.used()) {
                quantity(used.quantity(), false);
                var material = materials.get(used.ingredientId());
                postLine(w, doc, material, used.quantity().negate(), cost(w, material), "WASTE", at, true);
            }
        }
        return documentRow(w, doc);
    }

    public Document priorConsumption(InventoryIdentity w, Consumption request) {
        if (w == null || !"ORDER".equals(w.role()) || w.branchId() == null || w.userId() == null) {
            throw error(403, "Order identity required");
        }
        repo.scope(w);
        repo.lockBranch(w);
        String fingerprint = consumptionFingerprint(request);
        var prior = existing(w, "SALE", request.sourcePartId(), fingerprint);
        orderStream.check(w, request, fingerprint, prior == null ? null : prior.documentId());
        return prior;
    }

    private String consumptionFingerprint(Consumption request) {
        return hash(
                List.of(
                        request.variantId(),
                        request.quantity().stripTrailingZeros().toPlainString(),
                        request.occurredAt(),
                        request.trigger(),
                        request.optionItemIds().stream().sorted().toList()));
    }

    public ExpiryModels.Overview expiryLots(InventoryIdentity w) {
        scope(w, false);
        if ("KITCHEN".equals(w.role())) {
            throw error(403, "Inventory access required");
        }
        return new ExpiryWorkflow(repo.jdbc(), w).overview();
    }

    public ExpiryModels.Request proposeExpiry(InventoryIdentity w, ExpiryModels.Proposal input) {
        scope(w, false);
        if (!"STOREKEEPER".equals(w.role())) {
            throw error(403, "Storekeeper required");
        }
        repo.lockBranch(w);
        quantity(input.quantity(), false);
        return new ExpiryWorkflow(repo.jdbc(), w).propose(input);
    }

    public ExpiryModels.Request decideExpiry(InventoryIdentity w, UUID id, ExpiryModels.Decision decision) {
        scope(w, true);
        var flow = new ExpiryWorkflow(repo.jdbc(), w);
        var req = flow.request(id);
        String status = decision.approve() ? "APPROVED" : "REJECTED";
        if (status.equals(req.status())) {
            return req;
        }
        if (!"PENDING".equals(req.status())) {
            throw error(409, "Đề nghị đã được xử lý.");
        }
        if (!decision.approve()) {
            return flow.finish(id, status, null);
        }
        var entry = flow.verify(req.lotId(), req.quantity());
        var material = lock(w, List.of(entry.ingredientId())).get(entry.ingredientId());
        var balance = repo.jdbc().queryForObject(
                "select quantity from stock_balances where tenant_id=? and branch_id=? and ingredient_id=? for update",
                BigDecimal.class, w.tenantId(), w.branchId(), entry.ingredientId());
        if (balance == null || balance.compareTo(req.quantity()) < 0) {
            throw error(409, "Tồn kho không đủ để hủy.");
        }
        UUID doc = UUID.randomUUID();
        Instant at = Instant.now();
        insertDocument(w, doc, "WASTE", UUID.randomUUID(), hash(List.of(id, req.lotId())),
                encode(req), at, BigDecimal.ZERO, "EXPIRED");
        UUID line = postLine(w, doc, material, req.quantity().negate(), cost(w, material), "WASTE", at, false);
        if ("RAW".equals(entry.kind())) {
            PurchaseLots.allocate(repo.jdbc(), w, req.lotId(), line, req.quantity());
        } else {
            allocate(w, req.lotId(), line, req.quantity(), false);
        }
        return flow.finish(id, status, doc);
    }

    public Document waste(InventoryIdentity w, UUID lotId, Waste request) {
        scope(w, true);
        key(w, "WASTE", request.operationKey());
        String fingerprint =
                hash(
                        List.of(
                                lotId,
                                request.quantity().stripTrailingZeros().toPlainString(),
                                request.reason()));
        var prior = existing(w, "WASTE", request.operationKey(), fingerprint);
        if (prior != null) {
            return prior;
        }
        quantity(request.quantity(), false);
        var lot = lot(w, lotId);
        var material = lock(w, List.of(lot.ingredientId())).get(lot.ingredientId());
        lot = lot(w, lotId);
        if (!lot.expiresAt().isAfter(Instant.now())) {
            throw error(409, "Lô đã hết hạn cần có đề nghị hủy được duyệt.");
        }
        if (lot.remainingQuantity().compareTo(request.quantity()) < 0) {
            throw error(409, "Waste exceeds lot balance");
        }
        UUID doc = UUID.randomUUID();
        insertDocument(
                w,
                doc,
                "WASTE",
                request.operationKey(),
                fingerprint,
                encode(request),
                Instant.now(),
                BigDecimal.ZERO,
                request.reason());
        UUID line =
                postLine(
                        w,
                        doc,
                        material,
                        request.quantity().negate(),
                        cost(w, material),
                        "WASTE",
                        Instant.now(),
                        false);
        allocate(w, lotId, line, request.quantity(), false);
        return documentRow(w, doc);
    }

    public Document document(InventoryIdentity w, UUID id) {
        scope(w, false);
        return documentRow(w, id);
    }

    private Document documentRow(InventoryIdentity w, UUID id) {
        var docs =
                repo.jdbc()
                        .query(
                                "select * from inventory_processing_documents where tenant_id=? and branch_id=? and document_id=?",
                                (r, n) ->
                                        new Document(
                                                id,
                                                r.getObject("tenant_id", UUID.class),
                                                r.getObject("branch_id", UUID.class),
                                                r.getString("operation"),
                                                r.getTimestamp("occurred_at").toInstant(),
                                                r.getString("payload"),
                                                r.getBigDecimal("abnormal_loss"),
                                                List.of()),
                                w.tenantId(),
                                w.branchId(),
                                id);
        if (docs.isEmpty()) {
            throw error(404, "Processing document not found");
        }
        var d = docs.getFirst();
        var lines =
                repo.jdbc()
                        .query(
                                "select l.*,coalesce(c.unit_cost,l.unit_cost) as effective_cost,"
                                        + "coalesce(f.outstanding_quantity,0) as unallocated from inventory_processing_lines l left "
                                        + "join production_cost_resolutions c on c.tenant_id=l.tenant_id and c.branch_id=l.branch_id "
                                        + "and c.line_id=l.line_id left join production_deficits f on f.tenant_id=l.tenant_id and "
                                        + "f.branch_id=l.branch_id and f.line_id=l.line_id where l.tenant_id=? and l.branch_id=? and "
                                        + "l.document_id=? order by l.ingredient_id,l.line_id",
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
                                w.tenantId(),
                                w.branchId(),
                                id);
        BigDecimal loss = d.abnormalLoss();
        if (d.operation().equals("PRODUCTION")
                && lines.stream().noneMatch(l -> l.quantity().signum() > 0)) {
            loss =
                    lines.stream().anyMatch(l -> l.unitCost() == null)
                            ? null
                            : lines.stream()
                                    .map(l -> l.quantity().abs().multiply(l.unitCost()))
                                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        var warnings = new ArrayList<String>();
        if (lines.stream().anyMatch(l -> l.unitCost() == null)) {
            warnings.add("PENDING_COST: valuation requires reconciliation; not zero cost");
        }
        if (lines.stream().anyMatch(l -> l.unallocatedQuantity().signum() > 0)) {
            warnings.add("PENDING_LOT: insufficient eligible lots; no raw ingredient fallback");
        }
        if (repo.jdbc()
                .queryForObject(
                        "select exists(select 1 from stock_balances b join inventory_processing_lines l on "
                                + "l.tenant_id=b.tenant_id and l.branch_id=b.branch_id and l.ingredient_id=b.ingredient_id "
                                + "where l.tenant_id=? and l.branch_id=? and l.document_id=? and b.quantity<0)",
                        Boolean.class,
                        w.tenantId(),
                        w.branchId(),
                        id)) {
            warnings.add("NEGATIVE_STOCK: QD-04 reconciliation required");
        }
        return new Document(
                id,
                d.tenantId(),
                d.branchId(),
                d.operation(),
                d.occurredAt(),
                d.payload(),
                loss,
                lines,
                warnings);
    }

    private Document existing(InventoryIdentity w, String operation, UUID key, String fingerprint) {
        var prior =
                repo.jdbc()
                        .query(
                                "select document_id,fingerprint from inventory_processing_documents where tenant_id=? and "
                                        + "branch_id=? and operation=? and operation_key=?",
                                (r, n) -> Map.entry(r.getObject(1, UUID.class), r.getString(2)),
                                w.tenantId(),
                                w.branchId(),
                                operation,
                                key);
        if (prior.isEmpty()) {
            return null;
        }
        if (!prior.getFirst().getValue().equals(fingerprint)) {
            throw error(409, "Operation key reused with different content");
        }
        return documentRow(w, prior.getFirst().getKey());
    }

    private void insertDocument(
            InventoryIdentity w,
            UUID id,
            String op,
            UUID key,
            String hash,
            String payload,
            Instant at,
            BigDecimal loss,
            String reason) {
        repo.jdbc()
                .update(
                        "insert into inventory_processing_documents(document_id,tenant_id,branch_id,operation,"
                                + "operation_key,fingerprint,payload,occurred_at,created_by,abnormal_loss,reason) values (?,?,"
                                + "?,?,?,?,?,?,?,?,?)",
                        id,
                        w.tenantId(),
                        w.branchId(),
                        op,
                        key,
                        hash,
                        payload,
                        Timestamp.from(at),
                        w.userId(),
                        loss,
                        reason);
    }

    private UUID postLine(
            InventoryIdentity w,
            UUID doc,
            Ingredient material,
            BigDecimal q,
            BigDecimal cost,
            String reason,
            Instant at,
            boolean pick) {
        UUID line = UUID.randomUUID();
        repo.jdbc()
                .update(
                        "insert into inventory_processing_lines(line_id,tenant_id,branch_id,document_id,"
                                + "ingredient_id,quantity,unit_cost) values (?,?,?,?,?,?,?)",
                        line,
                        w.tenantId(),
                        w.branchId(),
                        doc,
                        material.ingredientId(),
                        q,
                        cost);
        BigDecimal balance =
                repo.jdbc()
                        .queryForObject(
                                "insert into stock_balances(tenant_id,branch_id,ingredient_id,quantity) values (?,?,?,?) on "
                                        + "conflict(tenant_id,branch_id,ingredient_id) do update set "
                                        + "quantity=stock_balances.quantity+excluded.quantity returning quantity",
                                BigDecimal.class,
                                w.tenantId(),
                                w.branchId(),
                                material.ingredientId(),
                                q);
        repo.jdbc()
                .update(
                        "insert into stock_movements(tenant_id,branch_id,ingredient_id,qty_change,balance_after,"
                                + "reason,ref_type,ref_id,cost_at_moment,created_by) values (?,?,?,?,?,?,'PROCESS_LINE',?,?,?)",
                        w.tenantId(),
                        w.branchId(),
                        material.ingredientId(),
                        q,
                        balance,
                        reason,
                        line,
                        cost,
                        w.userId());
        if (pick && q.signum() < 0 && material.kind().equals("RAW")) {
            PurchaseLots.consume(repo.jdbc(), w, material.ingredientId(), line, q.abs(), at, balance);
        }
        if (pick && q.signum() < 0 && material.kind().equals("SEMI_FINISHED")) {
            BigDecimal left = pick(w, material.ingredientId(), line, q.abs(), at, false);
            if (left.signum() > 0) {
                repo.jdbc()
                        .update(
                                "insert into production_deficits(line_id,tenant_id,branch_id,ingredient_id,occurred_at,"
                                        + "original_quantity,outstanding_quantity) values (?,?,?,?,?,?,?)",
                                line,
                                w.tenantId(),
                                w.branchId(),
                                material.ingredientId(),
                                Timestamp.from(at),
                                left,
                                left);
            }
        }
        return line;
    }

    private BigDecimal cost(InventoryIdentity w, Ingredient material) {
        boolean known =
                repo.jdbc()
                        .queryForObject(
                                "select exists(select 1 from inventory_valuation_events where tenant_id=? and ingredient_id=? and active)",
                                Boolean.class,
                                w.tenantId(),
                                material.ingredientId());
        boolean pending =
                repo.jdbc()
                        .queryForObject(
                                "select exists(select 1 from production_pending_costs where tenant_id=? and ingredient_id=? "
                                        + "and quantity>0 and not resolved)",
                                Boolean.class,
                                w.tenantId(),
                                material.ingredientId());
        return known && !pending
                ? repo.get(w.tenantId(), material.ingredientId(), false).avgCost()
                : null;
    }

    private void acquire(
            InventoryIdentity w, Ingredient out, UUID ref, BigDecimal quantity, BigDecimal amount) {
        ReceiptValuation.record(
                repo.jdbc(), w.tenantId(), out.ingredientId(), ref, null, quantity, amount);
        BigDecimal avg =
                repo.jdbc()
                        .queryForObject(
                                "select round(sum(amount)/sum(quantity),2) from inventory_valuation_events where tenant_id=? "
                                        + "and ingredient_id=? and active",
                                BigDecimal.class,
                                w.tenantId(),
                                out.ingredientId());
        repo.jdbc()
                .update(
                        "update ingredients set avg_cost=?,cost_quantity=cost_quantity+?,version=version+1 where "
                                + "tenant_id=? and ingredient_id=?",
                        avg,
                        quantity,
                        w.tenantId(),
                        out.ingredientId());
    }

    private BigDecimal pick(
            InventoryIdentity w,
            UUID ingredient,
            UUID line,
            BigDecimal required,
            Instant at,
            boolean reconcile) {
        // Reconciliation may link an already-consumed historical lot; dispatch never picks expired
        // lots now.
        String current = reconcile ? "" : " and expires_at>current_timestamp";
        var lots =
                repo.jdbc()
                        .query(
                                "select lot_id,remaining_quantity from production_lots where tenant_id=? and branch_id=? and "
                                        + "ingredient_id=? and not blocked and remaining_quantity>0 and produced_at<=? and expires_at>?"
                                        + current
                                        + " order by expires_at,produced_at,lot_id for update",
                                (r, n) -> Map.entry(r.getObject(1, UUID.class), r.getBigDecimal(2)),
                                w.tenantId(),
                                w.branchId(),
                                ingredient,
                                Timestamp.from(at),
                                Timestamp.from(at));
        BigDecimal left = required;
        for (var lot : lots) {
            BigDecimal take = left.min(lot.getValue());
            if (take.signum() > 0) {
                allocate(w, lot.getKey(), line, take, reconcile);
            }
            left = left.subtract(take);
            if (left.signum() == 0) {
                break;
            }
        }
        return left;
    }

    private void allocate(
            InventoryIdentity w, UUID lot, UUID line, BigDecimal q, boolean reconciled) {
        int changed =
                repo.jdbc()
                        .update(
                                "update production_lots set remaining_quantity=remaining_quantity-? where tenant_id=? and "
                                        + "branch_id=? and lot_id=? and remaining_quantity>=?",
                                q,
                                w.tenantId(),
                                w.branchId(),
                                lot,
                                q);
        if (changed != 1) {
            throw error(409, "Lot balance changed");
        }
        repo.jdbc()
                .update(
                        "insert into production_allocations(allocation_id,tenant_id,branch_id,lot_id,line_id,"
                                + "quantity,reconciled) values (?,?,?,?,?,?,?)",
                        UUID.randomUUID(),
                        w.tenantId(),
                        w.branchId(),
                        lot,
                        line,
                        q,
                        reconciled);
    }

    public List<Lot> lots(InventoryIdentity w, UUID ingredient) {
        scope(w, false);
        repo.get(w.tenantId(), ingredient, false);
        return repo.jdbc()
                .query(
                        "select p.*,coalesce(c.unit_cost,l.unit_cost) as effective_cost from production_lots p join "
                                + "inventory_processing_lines l on l.line_id=p.output_line_id and l.tenant_id=p.tenant_id and "
                                + "l.branch_id=p.branch_id left join production_cost_resolutions c on c.tenant_id=l.tenant_id "
                                + "and c.branch_id=l.branch_id and c.line_id=l.line_id where p.tenant_id=? and p.branch_id=? "
                                + "and p.ingredient_id=? order by expires_at,lot_id",
                        (r, n) ->
                                new Lot(
                                        r.getObject("lot_id", UUID.class),
                                        r.getObject("tenant_id", UUID.class),
                                        r.getObject("branch_id", UUID.class),
                                        r.getObject("batch_id", UUID.class),
                                        ingredient,
                                        r.getTimestamp("produced_at").toInstant(),
                                        r.getTimestamp("expires_at").toInstant(),
                                        r.getBigDecimal("received_quantity"),
                                        r.getBigDecimal("remaining_quantity"),
                                        r.getBoolean("blocked"),
                                        !r.getBoolean("blocked")
                                                && r.getTimestamp("expires_at")
                                                        .toInstant()
                                                        .isAfter(Instant.now())
                                                && r.getBigDecimal("remaining_quantity").signum()
                                                        > 0,
                                        r.getBigDecimal("effective_cost") == null
                                                ? "PENDING"
                                                : "KNOWN"),
                        w.tenantId(),
                        w.branchId(),
                        ingredient);
    }

    private Lot lot(InventoryIdentity w, UUID id) {
        var ids =
                repo.jdbc()
                        .query(
                                "select ingredient_id from production_lots where tenant_id=? and branch_id=? and lot_id=?",
                                (r, n) -> r.getObject(1, UUID.class),
                                w.tenantId(),
                                w.branchId(),
                                id);
        if (ids.isEmpty()) {
            throw error(404, "Lot not found");
        }
        return lots(w, ids.getFirst()).stream()
                .filter(l -> l.lotId().equals(id))
                .findFirst()
                .orElseThrow();
    }

    public List<Deficit> deficits(InventoryIdentity w) {
        scope(w, false);
        return repo.jdbc()
                .query(
                        "select * from production_deficits where tenant_id=? and branch_id=? and "
                                + "outstanding_quantity>0 order by occurred_at,line_id",
                        (r, n) ->
                                new Deficit(
                                        r.getObject("line_id", UUID.class),
                                        r.getObject("ingredient_id", UUID.class),
                                        r.getTimestamp("occurred_at").toInstant(),
                                        r.getBigDecimal("original_quantity"),
                                        r.getBigDecimal("outstanding_quantity")),
                        w.tenantId(),
                        w.branchId());
    }

    public void reconcile(InventoryIdentity w, UUID ingredient) {
        scope(w, true);
        lock(w, List.of(ingredient));
        reconcileLocked(w, ingredient);
    }

    private void reconcileLocked(InventoryIdentity w, UUID ingredient) {
        for (var d :
                repo.jdbc()
                        .query(
                                "select * from production_deficits where tenant_id=? and branch_id=? and ingredient_id=? and "
                                        + "outstanding_quantity>0 order by occurred_at,line_id for update",
                                (r, n) ->
                                        new Deficit(
                                                r.getObject("line_id", UUID.class),
                                                ingredient,
                                                r.getTimestamp("occurred_at").toInstant(),
                                                r.getBigDecimal("original_quantity"),
                                                r.getBigDecimal("outstanding_quantity")),
                                w.tenantId(),
                                w.branchId(),
                                ingredient)) {
            BigDecimal left =
                    pick(w, ingredient, d.lineId(), d.outstandingQuantity(), d.occurredAt(), true);
            repo.jdbc()
                    .update(
                            "update production_deficits set outstanding_quantity=? where tenant_id=? and branch_id=? and line_id=?",
                            left,
                            w.tenantId(),
                            w.branchId(),
                            d.lineId());
        }
    }

    public int resolveCosts(InventoryIdentity w) {
        scope(w, true);
        var pending =
                repo.jdbc()
                        .query(
                                "select l.* from inventory_processing_lines l where l.tenant_id=? and l.branch_id=? and "
                                        + "l.unit_cost is null and not exists(select 1 from production_cost_resolutions c where "
                                        + "c.tenant_id=l.tenant_id and c.branch_id=l.branch_id and c.line_id=l.line_id) order by "
                                        + "l.document_id,l.line_id",
                                (r, n) ->
                                        new Line(
                                                r.getObject("line_id", UUID.class),
                                                r.getObject("ingredient_id", UUID.class),
                                                r.getBigDecimal("quantity"),
                                                null,
                                                "PENDING",
                                                BigDecimal.ZERO),
                                w.tenantId(),
                                w.branchId());
        var materials = lock(w, pending.stream().map(Line::ingredientId).toList());
        int resolved = 0;
        for (int pass = 0; pass <= pending.size(); pass++) {
            int count = 0;
            for (var line : pending) {
                if (repo.jdbc()
                                .queryForObject(
                                        "select count(*) from production_cost_resolutions where tenant_id=? and branch_id=? and line_id=?",
                                        Long.class,
                                        w.tenantId(),
                                        w.branchId(),
                                        line.lineId())
                        > 0) {
                    continue;
                }
                BigDecimal unitCost;
                UUID doc =
                        repo.jdbc()
                                .queryForObject(
                                        "select document_id from inventory_processing_lines where tenant_id=? and branch_id=? and "
                                                + "line_id=?",
                                        UUID.class,
                                        w.tenantId(),
                                        w.branchId(),
                                        line.lineId());
                if (line.quantity().signum() < 0) {
                    unitCost = cost(w, materials.get(line.ingredientId()));
                    if (unitCost == null) {
                        continue;
                    }
                } else {
                    var document = documentRow(w, doc);
                    if (document.lines().stream()
                            .filter(l -> l.quantity().signum() < 0)
                            .anyMatch(l -> l.unitCost() == null)) {
                        continue;
                    }
                    BigDecimal total =
                            document.lines().stream()
                                    .filter(l -> l.quantity().signum() < 0)
                                    .map(l -> l.quantity().abs().multiply(l.unitCost()))
                                    .reduce(BigDecimal.ZERO, BigDecimal::add);
                    if (document.abnormalLoss().compareTo(total) > 0) {
                        throw error(
                                409,
                                "Resolved input value is below declared abnormal loss; review document");
                    }
                    BigDecimal goods = total.subtract(document.abnormalLoss());
                    unitCost = goods.divide(line.quantity(), 2, RoundingMode.HALF_UP);
                    acquire(w, materials.get(line.ingredientId()), doc, line.quantity(), goods);
                }
                repo.jdbc()
                        .update(
                                "insert into production_cost_resolutions(resolution_id,tenant_id,branch_id,line_id,unit_cost,"
                                        + "resolved_by) values (?,?,?,?,?,?)",
                                UUID.randomUUID(),
                                w.tenantId(),
                                w.branchId(),
                                line.lineId(),
                                unitCost,
                                w.userId());
                count++;
            }
            resolved += count;
            if (count == 0) {
                break;
            }
        }
        return resolved;
    }

    public Document reverse(InventoryIdentity w, UUID batchId, Reversal request) {
        scope(w, true);
        key(w, "REVERSAL", request.operationKey());
        String fingerprint = hash(List.of(batchId, request.reason()));
        var prior = existing(w, "REVERSAL", request.operationKey(), fingerprint);
        if (prior != null) {
            return prior;
        }
        var b = batchRow(w, batchId, true);
        if (!b.status().equals("POSTED")) {
            throw error(409, "Only a posted batch may be corrected");
        }
        if (repo.jdbc()
                        .queryForObject(
                                "select count(*) from production_reversals where tenant_id=? and branch_id=? and batch_id=?",
                                Long.class,
                                w.tenantId(),
                                w.branchId(),
                                batchId)
                > 0) {
            throw error(409, "Batch already reversed");
        }
        var original = documentRow(w, batchId);
        var materials = lock(w, original.lines().stream().map(Line::ingredientId).toList());
        repo.rejectHistoricalStocktakeChange(w, materials.keySet(), original.occurredAt());
        if (original.lines().stream().anyMatch(l -> l.unitCost() == null)
                || original.lines().stream().noneMatch(l -> l.quantity().signum() > 0)) {
            throw error(
                    409, "Failed/unvalued batches require loss or accounting review, not reversal");
        }
        if (repo.jdbc()
                        .queryForObject(
                                "select count(*) from production_deficits f join inventory_processing_lines l on "
                                        + "l.tenant_id=f.tenant_id and l.branch_id=f.branch_id and l.line_id=f.line_id where "
                                        + "l.tenant_id=? and l.branch_id=? and l.document_id=?",
                                Long.class,
                                w.tenantId(),
                                w.branchId(),
                                batchId)
                > 0) {
            throw error(409, "Batch with allocation deficits cannot be reversed automatically");
        }
        var lot =
                lots(w, b.ingredientId()).stream()
                        .filter(l -> l.batchId().equals(batchId))
                        .findFirst()
                        .orElseThrow();
        boolean costUsed =
                repo.jdbc()
                        .queryForObject(
                                "select exists(select 1 from production_pending_costs p where p.tenant_id=? and "
                                        + "p.ingredient_id=? and p.reference_order>(select max(o.reference_order) from "
                                        + "production_pending_costs o join inventory_processing_lines l on l.tenant_id=o.tenant_id and "
                                        + "l.branch_id=o.branch_id and l.line_id=o.line_id where l.tenant_id=? and l.branch_id=? and "
                                        + "l.document_id=?))",
                                Boolean.class,
                                w.tenantId(),
                                b.ingredientId(),
                                w.tenantId(),
                                w.branchId(),
                                batchId);
        if (costUsed) {
            throw error(
                    409, "Subsequent cost dependencies require accounting review before reversal");
        }
        if (lot.remainingQuantity().compareTo(lot.receivedQuantity()) != 0) {
            throw error(409, "Output lot has downstream use; reversal forbidden");
        }
        UUID id = UUID.randomUUID();
        insertDocument(
                w,
                id,
                "REVERSAL",
                request.operationKey(),
                fingerprint,
                encode(List.of(batchId, request)),
                Instant.now(),
                BigDecimal.ZERO,
                request.reason());
        for (var line : original.lines()) {
            postLine(
                    w,
                    id,
                    materials.get(line.ingredientId()),
                    line.quantity().negate(),
                    line.unitCost(),
                    "PRODUCTION_VOID",
                    Instant.now(),
                    false);
        }
        PurchaseLots.restore(repo.jdbc(), w, batchId);
        var allocations =
                repo.jdbc()
                        .query(
                                "select a.lot_id,a.quantity from production_allocations a join inventory_processing_lines l "
                                        + "on l.tenant_id=a.tenant_id and l.branch_id=a.branch_id and l.line_id=a.line_id where "
                                        + "l.tenant_id=? and l.branch_id=? and l.document_id=?",
                                (r, n) -> Map.entry(r.getObject(1, UUID.class), r.getBigDecimal(2)),
                                w.tenantId(),
                                w.branchId(),
                                batchId);
        for (var a : allocations) {
            repo.jdbc()
                    .update(
                            "update production_lots set remaining_quantity=remaining_quantity+? where tenant_id=? and "
                                    + "branch_id=? and lot_id=?",
                            a.getValue(),
                            w.tenantId(),
                            w.branchId(),
                            a.getKey());
        }
        repo.jdbc()
                .update(
                        "update production_lots set remaining_quantity=0,blocked=true where tenant_id=? and branch_id=? and lot_id=?",
                        w.tenantId(),
                        w.branchId(),
                        lot.lotId());
        repo.jdbc()
                .update(
                        "update inventory_valuation_events set active=false where tenant_id=? and ingredient_id=? and ref_id=?",
                        w.tenantId(),
                        b.ingredientId(),
                        batchId);
        BigDecimal average =
                repo.jdbc()
                        .queryForObject(
                                "select coalesce(round(sum(amount)/nullif(sum(quantity),0),2),0) from "
                                        + "inventory_valuation_events where tenant_id=? and ingredient_id=? and active",
                                BigDecimal.class,
                                w.tenantId(),
                                b.ingredientId());
        repo.jdbc()
                .update(
                        "update ingredients set avg_cost=?,cost_quantity=cost_quantity-?,version=version+1 where "
                                + "tenant_id=? and ingredient_id=?",
                        average,
                        lot.receivedQuantity(),
                        w.tenantId(),
                        b.ingredientId());
        repo.jdbc()
                .update(
                        "insert into production_reversals(batch_id,tenant_id,branch_id,document_id) values (?,?,?,?)",
                        batchId,
                        w.tenantId(),
                        w.branchId(),
                        id);
        return documentRow(w, id);
    }

    private void match(Batch b, String match) {
        if (match == null) {
            throw error(428, "If-Match required");
        }
        if (!etag(b).equals(match)) {
            throw error(412, "Batch changed; reload");
        }
    }

    public static String etag(Batch b) {
        return "\"" + b.batchId() + ":" + b.version() + "\"";
    }

    private void quantity(BigDecimal q, boolean zero) {
        if (q == null || q.signum() < 0 || (!zero && q.signum() == 0)) {
            throw error(400, "Invalid quantity");
        }
        try {
            if (q.setScale(3, RoundingMode.UNNECESSARY).precision() > 12) {
                throw error(400, "Quantity overflow");
            }
        } catch (ArithmeticException e) {
            throw error(400, "Quantity requires at most 3 decimals");
        }
    }

    private String encode(Object object) {
        try {
            return json.writeValueAsString(object);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private <T> T decode(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String hash(Object value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(encode(value).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private InventoryException error(int status, String message) {
        return new InventoryException(status, message);
    }
}
