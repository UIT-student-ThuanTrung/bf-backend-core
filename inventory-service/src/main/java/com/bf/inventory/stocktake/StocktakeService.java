package com.bf.inventory.stocktake;

import com.bf.inventory.production.PurchaseLots;
import static com.bf.inventory.stocktake.StocktakeModels.Action;
import static com.bf.inventory.stocktake.StocktakeModels.Approve;
import static com.bf.inventory.stocktake.StocktakeModels.Count;
import static com.bf.inventory.stocktake.StocktakeModels.CountPart;
import static com.bf.inventory.stocktake.StocktakeModels.Create;
import static com.bf.inventory.stocktake.StocktakeModels.Detail;
import static com.bf.inventory.stocktake.StocktakeModels.Reason;
import static com.bf.inventory.stocktake.StocktakeModels.Review;
import static com.bf.inventory.stocktake.StocktakeModels.ReviewInput;
import static com.bf.inventory.stocktake.StocktakeModels.ReviewLine;
import static com.bf.inventory.stocktake.StocktakeModels.Scope;
import static com.bf.inventory.stocktake.StocktakeModels.Stocktake;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryModels;
import com.bf.inventory.api.InventoryModels.Page;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import com.bf.inventory.service.ReceiptValuation;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

@Service
@Transactional
public class StocktakeService {
    private final InventoryRepository repo;
    private final Set<String> certifiedScopes;
    private final String certificationReference;
    private final ObjectMapper json =
            new ObjectMapper()
                    .findAndRegisterModules()
                    .configure(
                            com.fasterxml.jackson.databind.SerializationFeature
                                    .ORDER_MAP_ENTRIES_BY_KEYS,
                            true);

    public StocktakeService(
            InventoryRepository repo,
            @Value("${inventory.stocktake.inventory-only-scopes:}") String scopes,
            @Value("${inventory.stocktake.certification-reference:}") String reference) {
        this.repo = repo;
        this.certificationReference = reference.trim();
        var parsed = new HashSet<String>();
        if (!scopes.isBlank()) {
            for (var scope : scopes.split(",")) {
                var ids = scope.trim().split("/", -1);
                if (ids.length != 2) {
                    throw new IllegalArgumentException(
                            "Stocktake scope must be tenantUUID/branchUUID");
                }
                parsed.add(UUID.fromString(ids[0]) + "/" + UUID.fromString(ids[1]));
            }
        }
        if (!parsed.isEmpty()
                && (certificationReference.isBlank() || certificationReference.length() > 500)) {
            throw new IllegalArgumentException(
                    "A stocktake cutover certification reference is required");
        }
        certifiedScopes = Set.copyOf(parsed);
    }

    private void scope(InventoryIdentity w, boolean write) {
        if (w == null || w.tenantId() == null || w.branchId() == null || w.userId() == null) {
            throw error(403, "STOCKTAKE_FORBIDDEN", "Verified tenant/branch/user required");
        }
        if (w.role() == null || !Set.of("OWNER", "MANAGER", "STOREKEEPER").contains(w.role())) {
            throw error(403, "STOCKTAKE_FORBIDDEN", "Stocktake permission required");
        }
        repo.scope(w);
        if (write) {
            repo.lockBranch(w);
        }
    }

    private void manager(InventoryIdentity w) {
        if (!Set.of("OWNER", "MANAGER").contains(w.role())) {
            throw error(403, "STOCKTAKE_FORBIDDEN", "Manager approval required");
        }
    }

    private String certify(InventoryIdentity w) {
        if (repo.hasOrderConsumptionStream(w)) {
            throw error(
                    409,
                    "LEGACY_SOURCE_UNCERTIFIED",
                    "Order stream is enrolled; Inventory-only certification does not apply");
        }
        if (!certifiedScopes.contains(w.tenantId() + "/" + w.branchId())) {
            throw error(
                    409,
                    "LEGACY_SOURCE_UNCERTIFIED",
                    "Inventory-only scope has not been certified by operations");
        }
        repo.jdbc()
                .update(
                        "insert into inventory_only_certifications(tenant_id,branch_id,reference,certified_by) "
                                + "values (?,?,?,?) on conflict do nothing",
                        w.tenantId(),
                        w.branchId(),
                        certificationReference,
                        w.userId());
        String saved =
                repo.jdbc()
                        .queryForObject(
                                "select reference from inventory_only_certifications where tenant_id=? and branch_id=?",
                                String.class,
                                w.tenantId(),
                                w.branchId());
        if (!certificationReference.equals(saved)) {
            throw error(
                    409,
                    "CHECKPOINT_INVALIDATED",
                    "Certification changed; cutover review required");
        }
        return saved;
    }

    private record Header(
            UUID id,
            Scope scope,
            String group,
            String status,
            long version,
            UUID round,
            UUID startedBy,
            UUID approvedBy) {}

    private Header header(InventoryIdentity w, UUID id, boolean lock) {
        var rows =
                repo.jdbc()
                        .query(
                                "select * from inventory_stocktakes where tenant_id=? and branch_id=? and stocktake_id=?"
                                        + (lock ? " for update" : ""),
                                (r, n) ->
                                        new Header(
                                                id,
                                                Scope.valueOf(r.getString("scope")),
                                                r.getString("group_name"),
                                                r.getString("status"),
                                                r.getLong("version"),
                                                r.getObject("active_round_id", UUID.class),
                                                r.getObject("started_by", UUID.class),
                                                r.getObject("approved_by", UUID.class)),
                                w.tenantId(),
                                w.branchId(),
                                id);
        if (rows.isEmpty()) {
            throw error(404, "STOCKTAKE_NOT_FOUND", "Stocktake not found");
        }
        return rows.getFirst();
    }

    private record Round(Instant at, long revision, String certification) {}

    private Round round(InventoryIdentity w, UUID id) {
        return repo.jdbc()
                .queryForObject(
                        "select * from inventory_stocktake_rounds where tenant_id=? and branch_id=? and round_id=?",
                        (r, n) ->
                                new Round(
                                        r.getTimestamp("snapshot_at").toInstant(),
                                        r.getLong("local_revision"),
                                        r.getString("certification_reference")),
                        w.tenantId(),
                        w.branchId(),
                        id);
    }

    private void match(Header h, String expected) {
        if (expected == null) {
            throw error(428, "PRECONDITION_REQUIRED", "If-Match required");
        }
        if (!etag(h.id(), h.version()).equals(expected)) {
            throw error(412, "STOCKTAKE_VERSION_CONFLICT", "Stocktake changed; reload");
        }
    }

    private void state(Header h, String... allowed) {
        if (!List.of(allowed).contains(h.status())) {
            throw error(409, "INVALID_STOCKTAKE_STATE", "Invalid stocktake state");
        }
    }

    public static String etag(Stocktake s) {
        return etag(s.stocktakeId(), s.version());
    }

    private static String etag(UUID id, long version) {
        return "\"" + id + ":" + version + "\"";
    }

    public Stocktake get(InventoryIdentity w, UUID id) {
        scope(w, false);
        return load(w, header(w, id, true));
    }

    private Stocktake load(InventoryIdentity w, Header h) {
        var r = round(w, h.round());
        var details =
                repo.jdbc()
                        .query(
                                "select * from inventory_stocktake_details where tenant_id=? and branch_id=? and round_id=? "
                                        + "order by ingredient_id",
                                (row, n) -> {
                                    BigDecimal counted = row.getBigDecimal("counted_qty"),
                                            system = row.getBigDecimal("system_qty"),
                                            cost = row.getBigDecimal("snapshot_cost");
                                    var diff =
                                            counted == null
                                                    ? null
                                                    : StocktakeCounting.quantity(
                                                            counted.subtract(system));
                                    return new Detail(
                                            row.getObject("detail_id", UUID.class),
                                            row.getObject("ingredient_id", UUID.class),
                                            row.getString("name"),
                                            row.getString("base_unit"),
                                            units(row.getString("units")),
                                            system,
                                            cost,
                                            counted,
                                            diff,
                                            diff == null || cost == null
                                                    ? null
                                                    : diff.multiply(cost)
                                                            .setScale(0, RoundingMode.HALF_UP),
                                            row.getString("reason_code") == null
                                                    ? null
                                                    : Reason.valueOf(row.getString("reason_code")),
                                            parts(row.getString("count_parts")));
                                },
                                w.tenantId(),
                                w.branchId(),
                                h.round());
        return new Stocktake(
                h.id(),
                w.tenantId(),
                w.branchId(),
                h.scope(),
                h.group(),
                h.status(),
                h.version(),
                h.round(),
                r.at(),
                r.revision(),
                h.startedBy(),
                h.approvedBy(),
                "SHADOW_UNCONFIGURED",
                details);
    }

    public Page<Stocktake> list(InventoryIdentity w, int page, int size) {
        scope(w, false);
        if (page < 0 || size < 1 || size > 100) {
            throw error(400, "INVALID_PAGINATION", "Invalid pagination");
        }
        long count =
                repo.jdbc()
                        .queryForObject(
                                "select count(*) from inventory_stocktakes where tenant_id=? and branch_id=?",
                                Long.class,
                                w.tenantId(),
                                w.branchId());
        var ids =
                repo.jdbc()
                        .query(
                                "select stocktake_id from inventory_stocktakes where tenant_id=? and branch_id=? order by "
                                        + "created_at desc,stocktake_id limit ? offset ?",
                                (r, n) -> r.getObject(1, UUID.class),
                                w.tenantId(),
                                w.branchId(),
                                size,
                                (long) page * size);
        return new Page<>(
                ids.stream().map(id -> load(w, header(w, id, true))).toList(),
                page,
                size,
                count,
                (count + size - 1) / size);
    }

    public Stocktake create(InventoryIdentity w, UUID key, Create input) {
        scope(w, true);
        String fingerprint = hash("CREATE", input);
        var prior = prior(w, key, "CREATE", fingerprint);
        if (prior != null) {
            return prior;
        }
        if (input.scope() == null
                || (input.scope() == Scope.GROUP
                        && (input.groupName() == null || input.groupName().isBlank()))
                || (input.scope() == Scope.ALL && input.groupName() != null)) {
            throw error(
                    400,
                    "INVALID_STOCKTAKE_SCOPE",
                    "ALL has no group; GROUP requires a group name");
        }
        String cert = certify(w);
        UUID id = UUID.randomUUID(), round = UUID.randomUUID();
        repo.jdbc()
                .update(
                        "insert into inventory_stocktakes(stocktake_id,tenant_id,branch_id,scope,group_name,"
                                + "active_round_id,started_by) values (?,?,?,?,?,?,?)",
                        id,
                        w.tenantId(),
                        w.branchId(),
                        input.scope().name(),
                        input.groupName(),
                        round,
                        w.userId());
        snapshot(w, id, round, input.scope(), input.groupName(), cert, null, null);
        audit(w, id, round, "CREATE", null, input);
        return finish(w, key, "CREATE", fingerprint, id);
    }

    private void snapshot(
            InventoryIdentity w,
            UUID id,
            UUID roundId,
            Scope scope,
            String group,
            String cert,
            String reason,
            List<UUID> fixed) {
        List<UUID> ids =
                fixed == null
                        ? repo.jdbc()
                                .query(
                                        "select ingredient_id from ingredients where tenant_id=? and kind='RAW' and (cast(? as text) "
                                                + "is null or group_name=?) order by ingredient_id",
                                        (r, n) -> r.getObject(1, UUID.class),
                                        w.tenantId(),
                                        scope == Scope.GROUP ? group : null,
                                        scope == Scope.GROUP ? group : null)
                        : fixed;
        if (ids.isEmpty()) {
            throw error(409, "EMPTY_STOCKTAKE_SCOPE", "No RAW ingredients in stocktake scope");
        }
        var materials = new ArrayList<InventoryModels.Ingredient>();
        for (UUID ingredient : ids) {
            var material = repo.get(w.tenantId(), ingredient, true);
            if (!material.kind().equals("RAW")) {
                throw error(
                        409, "LOT_RECONCILIATION_REQUIRED", "Only RAW stocktakes are supported");
            }
            long overlap =
                    repo.jdbc()
                            .queryForObject(
                                    "select count(*) from inventory_stocktake_claims where tenant_id=? and branch_id=? and "
                                            + "ingredient_id=? and active and stocktake_id<>?",
                                    Long.class,
                                    w.tenantId(),
                                    w.branchId(),
                                    ingredient,
                                    id);
            if (overlap > 0) {
                throw error(
                        409,
                        "STOCKTAKE_OVERLAP",
                        "An ingredient already belongs to an active stocktake");
            }
            materials.add(material);
        }
        long revision = repo.localRevision(w);
        repo.jdbc()
                .update(
                        "insert into inventory_stocktake_rounds(round_id,tenant_id,branch_id,stocktake_id,"
                                + "local_revision,certification_reference,reason) values (?,?,?,?,?,?,?)",
                        roundId,
                        w.tenantId(),
                        w.branchId(),
                        id,
                        revision,
                        cert,
                        reason);
        for (var material : materials) {
            var units = new TreeMap<String, BigDecimal>();
            units.put(material.baseUnit().toLowerCase(Locale.ROOT), BigDecimal.ONE);
            material.units()
                    .forEach(
                            u ->
                                    units.put(
                                            u.unitName().toLowerCase(Locale.ROOT),
                                            u.factorToBase()));
            repo.jdbc()
                    .update(
                            "insert into inventory_stocktake_details(detail_id,tenant_id,branch_id,round_id,"
                                    + "ingredient_id,name,base_unit,units,system_qty,snapshot_cost) values (?,?,?,?,?,?,?,?,?,?)",
                            UUID.randomUUID(),
                            w.tenantId(),
                            w.branchId(),
                            roundId,
                            material.ingredientId(),
                            material.name(),
                            material.baseUnit(),
                            encode(units),
                            balance(w, material.ingredientId()),
                            knownCost(w, material.ingredientId(), material.avgCost()));
            repo.jdbc()
                    .update(
                            "insert into inventory_stocktake_claims(tenant_id,branch_id,ingredient_id,stocktake_id) "
                                    + "values (?,?,?,?) on conflict do nothing",
                            w.tenantId(),
                            w.branchId(),
                            material.ingredientId(),
                            id);
        }
    }

    public Stocktake count(
            InventoryIdentity w, UUID id, UUID detailId, String expected, Count input) {
        scope(w, true);
        var h = header(w, id, true);
        match(h, expected);
        state(h, "OPEN");
        var current = load(w, h);
        var detail =
                current.details().stream()
                        .filter(d -> d.detailId().equals(detailId))
                        .findFirst()
                        .orElseThrow(
                                () -> error(404, "STOCKTAKE_NOT_FOUND", "Count detail not found"));
        String units =
                repo.jdbc()
                        .queryForObject(
                                "select units from inventory_stocktake_details where tenant_id=? and branch_id=? and detail_id=?",
                                String.class,
                                w.tenantId(),
                                w.branchId(),
                                detailId);
        var normalized =
                StocktakeCounting.normalize(input.parts(), units(units), current.snapshotAt());
        if (normalized != null
                && normalized.compareTo(detail.systemQty()) != 0
                && input.reasonCode() == null) {
            throw error(
                    400,
                    "COUNT_RECONCILIATION_REQUIRED",
                    "A reason is required for a count difference");
        }
        repo.jdbc()
                .update(
                        "update inventory_stocktake_details set counted_qty=?,reason_code=?,count_parts=? where "
                                + "tenant_id=? and branch_id=? and detail_id=?",
                        normalized,
                        input.reasonCode() == null ? null : input.reasonCode().name(),
                        encode(input.parts()),
                        w.tenantId(),
                        w.branchId(),
                        detailId);
        audit(w, id, h.round(), "COUNT", detailId, input);
        bump(w, id, null);
        return load(w, header(w, id, false));
    }

    public Stocktake transition(
            InventoryIdentity w, UUID id, String expected, UUID key, String action, Action input) {
        scope(w, true);
        if (!Set.of("SUBMIT", "REJECT", "CANCEL", "RECOUNT").contains(action)) {
            throw new IllegalArgumentException("Unknown action");
        }
        String fingerprint = hash(action, id, input);
        var prior = prior(w, key, action, fingerprint);
        if (prior != null) {
            return prior;
        }
        var h = header(w, id, true);
        match(h, expected);
        var current = load(w, h);
        if (input == null || input.reason() == null || input.reason().isBlank()) {
            throw error(400, "COUNT_RECONCILIATION_REQUIRED", "Reason required");
        }
        switch (action) {
            case "SUBMIT" -> {
                state(h, "OPEN");
                if (current.details().stream().anyMatch(d -> d.countedQty() == null)) {
                    throw error(
                            409,
                            "COUNT_RECONCILIATION_REQUIRED",
                            "All details must be counted, including zero counts");
                }
                bump(w, id, "SUBMITTED");
            }
            case "REJECT" -> {
                manager(w);
                state(h, "SUBMITTED");
                bump(w, id, "OPEN");
            }
            case "CANCEL" -> {
                manager(w);
                state(h, "OPEN", "SUBMITTED");
                release(w, id);
                bump(w, id, "CANCELLED");
            }
            case "RECOUNT" -> {
                manager(w);
                state(h, "OPEN", "SUBMITTED");
                UUID next = UUID.randomUUID();
                repo.jdbc()
                        .update(
                                "update inventory_stocktakes set active_round_id=?,status='OPEN',version=version+1 where "
                                        + "tenant_id=? and branch_id=? and stocktake_id=?",
                                next,
                                w.tenantId(),
                                w.branchId(),
                                id);
                snapshot(
                        w,
                        id,
                        next,
                        h.scope(),
                        h.group(),
                        certify(w),
                        input.reason(),
                        current.details().stream()
                                .map(Detail::ingredientId)
                                .sorted(Comparator.comparing(UUID::toString))
                                .toList());
            }
            default -> throw new IllegalArgumentException("Unknown action");
        }
        audit(w, id, h.round(), action, null, input);
        return finish(w, key, action, fingerprint, id);
    }

    public Review review(InventoryIdentity w, UUID id, ReviewInput input) {
        scope(w, true);
        return reviewLocked(w, header(w, id, true), input);
    }

    private Review reviewLocked(InventoryIdentity w, Header h, ReviewInput input) {
        var current = load(w, h);
        var overrides = input.unitCostOverrides();
        if (overrides == null) {
            throw error(
                    400,
                    "VALUATION_PENDING",
                    "Cost overrides must be supplied explicitly (empty allowed)");
        }
        if (!overrides.isEmpty()
                && (input.overrideReason() == null || input.overrideReason().isBlank())) {
            throw error(400, "VALUATION_PENDING", "Cost override reason required");
        }
        if (!overrides.isEmpty()) {
            manager(w);
        }
        var lines = new ArrayList<ReviewLine>();
        var remaining = new HashSet<>(overrides.keySet());
        for (var detail : current.details()) {
            var material = repo.get(w.tenantId(), detail.ingredientId(), true);
            BigDecimal cost = knownCost(w, detail.ingredientId(), material.avgCost());
            if (overrides.containsKey(detail.detailId())) {
                if (detail.diffQty() == null || detail.diffQty().signum() <= 0) {
                    throw error(
                            400,
                            "VALUATION_PENDING",
                            "Only positive count differences may override acquisition cost");
                }
                // A pending upstream dependency cannot be made known by an override.
                if (!pendingCost(w, detail.ingredientId())) {
                    cost = overrides.get(detail.detailId());
                } else {
                    cost = null;
                }
                if (cost != null
                        && (cost.signum() < 0
                                || cost.scale() > 2
                                || cost.precision() - cost.scale() > 12)) {
                    throw error(400, "VALUATION_PENDING", "Invalid override cost");
                }
                remaining.remove(detail.detailId());
            }
            BigDecimal balance = balance(w, detail.ingredientId()), diff = detail.diffQty();
            lines.add(
                    new ReviewLine(
                            detail.detailId(),
                            detail.ingredientId(),
                            detail.systemQty(),
                            detail.countedQty(),
                            diff,
                            detail.diffValue(),
                            balance,
                            balance.subtract(detail.systemQty()),
                            diff == null ? null : StocktakeCounting.quantity(balance.add(diff)),
                            cost,
                            cost == null ? "PENDING_COST" : "KNOWN"));
        }
        if (!remaining.isEmpty()) {
            throw error(400, "VALUATION_PENDING", "Override refers to a detail outside this round");
        }
        long revision = repo.localRevision(w);
        boolean participated =
                repo.jdbc()
                        .queryForObject(
                                "select exists(select 1 from inventory_stocktake_audit where tenant_id=? and branch_id=? and "
                                        + "stocktake_id=? and action='COUNT' and actor_id=?)",
                                Boolean.class,
                                w.tenantId(),
                                w.branchId(),
                                h.id(),
                                w.userId());
        String fingerprint =
                hash(current, lines, revision, round(w, h.round()).certification(), input);
        return new Review(
                h.id(),
                h.version(),
                h.round(),
                revision,
                fingerprint,
                "SHADOW_UNCONFIGURED",
                participated,
                lines);
    }

    public Stocktake approve(
            InventoryIdentity w, UUID id, String expected, UUID key, Approve input) {
        scope(w, true);
        manager(w);
        String fingerprint = hash("APPROVE", id, input);
        var prior = prior(w, key, "APPROVE", fingerprint);
        if (prior != null) {
            return prior;
        }
        var h = header(w, id, true);
        match(h, expected);
        state(h, "SUBMITTED");
        certify(w);
        if (input.physicalReconciliationReference() == null
                || input.physicalReconciliationReference().isBlank()) {
            throw error(
                    409,
                    "COUNT_RECONCILIATION_REQUIRED",
                    "Physical reconciliation evidence required");
        }
        var review = reviewLocked(w, h, input.valuation());
        if (!review.fingerprint().equals(input.reviewFingerprint())) {
            throw error(
                    409,
                    "CHECKPOINT_INVALIDATED",
                    "Review changed; review the current balances and costs again");
        }
        if (review.lines().stream().anyMatch(l -> l.diffQty() == null)) {
            throw error(409, "COUNT_RECONCILIATION_REQUIRED", "Incomplete counts");
        }
        boolean differences = review.lines().stream().anyMatch(l -> l.diffQty().signum() != 0);
        if (differences && "MANAGER".equals(w.role()) && review.managerParticipated()) {
            throw error(
                    403,
                    "STOCKTAKE_SELF_APPROVAL",
                    "A participating manager cannot approve count differences without configured thresholds");
        }
        for (var line : review.lines()) {
            if (line.diffQty().signum() == 0) {
                continue;
            }
            if (line.postingCost() == null) {
                throw error(
                        409,
                        "VALUATION_PENDING",
                        "Every changed ingredient requires a known posting cost");
            }
            BigDecimal acquisitionAmount = line.diffQty().multiply(line.postingCost());
            if (line.diffQty().signum() > 0 && acquisitionAmount.setScale(8).precision() > 24) {
                throw error(
                        400,
                        "VALUATION_OVERFLOW",
                        "Acquisition value exceeds the valuation ledger precision");
            }
            UUID adjustment = UUID.randomUUID();
            repo.jdbc()
                    .update(
                            "insert into inventory_stocktake_adjustments(adjustment_id,tenant_id,branch_id,detail_id,"
                                    + "quantity,unit_cost) values (?,?,?,?,?,?)",
                            adjustment,
                            w.tenantId(),
                            w.branchId(),
                            line.detailId(),
                            line.diffQty(),
                            line.postingCost());
            var balance =
                    repo.jdbc()
                            .queryForObject(
                                    "insert into stock_balances(tenant_id,branch_id,ingredient_id,quantity) values (?,?,?,?) on "
                                            + "conflict(tenant_id,branch_id,ingredient_id) do update set "
                                            + "quantity=stock_balances.quantity+excluded.quantity returning quantity",
                                    BigDecimal.class,
                                    w.tenantId(),
                                    w.branchId(),
                                    line.ingredientId(),
                                    line.diffQty());
            PurchaseLots.checkBalance(repo.jdbc(), w, line.ingredientId(), balance);
            repo.jdbc()
                    .update(
                            "insert into stock_movements(tenant_id,branch_id,ingredient_id,qty_change,balance_after,"
                                    + "reason,ref_type,ref_id,cost_at_moment,created_by) values (?,?,?,?,?,'STOCKTAKE_ADJUST',"
                                    + "'STOCKTAKE_DETAIL',?,?,?)",
                            w.tenantId(),
                            w.branchId(),
                            line.ingredientId(),
                            line.diffQty(),
                            balance,
                            line.detailId(),
                            line.postingCost(),
                            w.userId());
            if (line.diffQty().signum() > 0) {
                ReceiptValuation.record(
                        repo.jdbc(),
                        w.tenantId(),
                        line.ingredientId(),
                        line.detailId(),
                        null,
                        line.diffQty(),
                        line.diffQty().multiply(line.postingCost()));
                BigDecimal average =
                        repo.jdbc()
                                .queryForObject(
                                        "select round(sum(amount)/sum(quantity),2) from inventory_valuation_events where tenant_id=? "
                                                + "and ingredient_id=? and active",
                                        BigDecimal.class,
                                        w.tenantId(),
                                        line.ingredientId());
                repo.jdbc()
                        .update(
                                "update ingredients set cost_quantity=cost_quantity+?,avg_cost=?,version=version+1 where "
                                        + "tenant_id=? and ingredient_id=?",
                                line.diffQty(),
                                average,
                                w.tenantId(),
                                line.ingredientId());
            }
        }
        release(w, id);
        audit(w, id, h.round(), "APPROVE", null, input);
        repo.jdbc()
                .update(
                        "update inventory_stocktakes set status='APPROVED',approved_by=?,approved_at=now(),"
                                + "version=version+1 where tenant_id=? and branch_id=? and stocktake_id=?",
                        w.userId(),
                        w.tenantId(),
                        w.branchId(),
                        id);
        return finish(w, key, "APPROVE", fingerprint, id);
    }

    private void bump(InventoryIdentity w, UUID id, String status) {
        repo.jdbc()
                .update(
                        "update inventory_stocktakes set status=coalesce(?,status),version=version+1 where "
                                + "tenant_id=? and branch_id=? and stocktake_id=?",
                        status,
                        w.tenantId(),
                        w.branchId(),
                        id);
    }

    private void release(InventoryIdentity w, UUID id) {
        repo.jdbc()
                .update(
                        "update inventory_stocktake_claims set active=false where tenant_id=? and branch_id=? and stocktake_id=?",
                        w.tenantId(),
                        w.branchId(),
                        id);
    }

    private BigDecimal balance(InventoryIdentity w, UUID ingredient) {
        return repo.jdbc()
                .queryForObject(
                        "select coalesce((select quantity from stock_balances where tenant_id=? and branch_id=? and ingredient_id=?),0)",
                        BigDecimal.class,
                        w.tenantId(),
                        w.branchId(),
                        ingredient);
    }

    private boolean pendingCost(InventoryIdentity w, UUID ingredient) {
        return repo.jdbc()
                .queryForObject(
                        "select exists(select 1 from production_pending_costs where tenant_id=? and ingredient_id=? and not resolved)",
                        Boolean.class,
                        w.tenantId(),
                        ingredient);
    }

    private BigDecimal knownCost(InventoryIdentity w, UUID ingredient, BigDecimal cost) {
        boolean acquired =
                repo.jdbc()
                        .queryForObject(
                                "select exists(select 1 from inventory_valuation_events where tenant_id=? and ingredient_id=? and active)",
                                Boolean.class,
                                w.tenantId(),
                                ingredient);
        return !acquired || pendingCost(w, ingredient) ? null : cost;
    }

    private void audit(
            InventoryIdentity w, UUID id, UUID round, String action, UUID detail, Object payload) {
        repo.jdbc()
                .update(
                        "insert into inventory_stocktake_audit(audit_id,tenant_id,branch_id,stocktake_id,round_id,"
                                + "action,actor_id,detail_id,payload) values (?,?,?,?,?,?,?,?,?)",
                        UUID.randomUUID(),
                        w.tenantId(),
                        w.branchId(),
                        id,
                        round,
                        action,
                        w.userId(),
                        detail,
                        encode(payload));
    }

    private Stocktake prior(InventoryIdentity w, UUID key, String action, String fingerprint) {
        var values =
                repo.jdbc()
                        .query(
                                "select action,fingerprint,response from inventory_stocktake_operations where tenant_id=? "
                                        + "and branch_id=? and operation_key=?",
                                (r, n) -> List.of(r.getString(1), r.getString(2), r.getString(3)),
                                w.tenantId(),
                                w.branchId(),
                                key);
        if (values.isEmpty()) {
            return null;
        }
        var row = values.getFirst();
        if (!row.get(0).equals(action) || !row.get(1).equals(fingerprint)) {
            throw error(409, "IDEMPOTENCY_CONFLICT", "Operation key reused with different content");
        }
        try {
            // Older operation snapshots predate tenantId in response DTOs. Keep
            // the historical result and restore scope from the scoped lookup.
            var saved = json.readValue(row.get(2), Stocktake.class);
            return new Stocktake(
                    saved.stocktakeId(),
                    w.tenantId(),
                    w.branchId(),
                    saved.scope(),
                    saved.groupName(),
                    saved.status(),
                    saved.version(),
                    saved.roundId(),
                    saved.snapshotAt(),
                    saved.localRevision(),
                    saved.startedBy(),
                    saved.approvedBy(),
                    saved.thresholdMode(),
                    saved.details());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Stocktake finish(
            InventoryIdentity w, UUID key, String action, String fingerprint, UUID id) {
        var result = load(w, header(w, id, false));
        repo.jdbc()
                .update(
                        "insert into inventory_stocktake_operations(tenant_id,branch_id,operation_key,action,"
                                + "fingerprint,response) values (?,?,?,?,?,?)",
                        w.tenantId(),
                        w.branchId(),
                        key,
                        action,
                        fingerprint,
                        encode(result));
        return result;
    }

    private List<CountPart> parts(String data) {
        try {
            return json.readValue(data, new TypeReference<List<CountPart>>() {});
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, BigDecimal> units(String data) {
        try {
            return json.readValue(data, new TypeReference<Map<String, BigDecimal>>() {});
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String hash(Object... values) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            encode(Arrays.asList(values))
                                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static InventoryException error(int status, String code, String message) {
        return new InventoryException(status, code, message);
    }
}
