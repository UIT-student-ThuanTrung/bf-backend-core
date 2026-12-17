package com.bf.order.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Order business state. Persistence serializes modifications under an Order version lock. */
public final class Order {
    public enum Type {
        DINE_IN,
        TAKEAWAY
    }

    public enum Source {
        POS,
        WAITER_TABLET
    }

    public enum Status {
        DRAFT,
        PENDING,
        PAID,
        PARTIALLY_REFUNDED,
        REFUNDED,
        CANCELLED
    }

    public enum Progress {
        DRAFT,
        QUEUED,
        IN_PROGRESS,
        DONE,
        SERVED,
        CANCELLED
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Option(
            UUID optionItemId,
            BigDecimal priceDeltaSnapshot,
            String optionName,
            String optionGroupName) {
        public Option(UUID optionItemId, BigDecimal priceDeltaSnapshot) {
            this(optionItemId, priceDeltaSnapshot, null, null);
        }

        public Option {
            Objects.requireNonNull(optionItemId);
            if (priceDeltaSnapshot == null
                    || priceDeltaSnapshot.scale() > 0
                    || priceDeltaSnapshot.abs().compareTo(new BigDecimal("999999999999")) > 0) {
                throw new OrderFailure(400, "INVALID_OPTION_PRICE");
            }
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Quote(
            UUID variantId,
            BigDecimal unitPriceSnapshot,
            BigDecimal vatRate,
            UUID prepAreaId,
            String revision,
            Instant verifiedAt,
            List<Option> options,
            UUID productId,
            UUID categoryId,
            String productName,
            String variantName) {
        public Quote(
                UUID variantId,
                BigDecimal unitPriceSnapshot,
                BigDecimal vatRate,
                UUID prepAreaId,
                String revision,
                Instant verifiedAt,
                List<Option> options) {
            this(
                    variantId,
                    unitPriceSnapshot,
                    vatRate,
                    prepAreaId,
                    revision,
                    verifiedAt,
                    options,
                    null,
                    null,
                    null,
                    null);
        }

        public Quote {
            Objects.requireNonNull(variantId);
            Objects.requireNonNull(prepAreaId);
            Objects.requireNonNull(verifiedAt);
            if (revision == null || revision.isBlank()) {
                throw new OrderFailure(503, "QUOTE_REVISION_REQUIRED");
            }
            unitPriceSnapshot = VatCalculator.money(unitPriceSnapshot);
            if (unitPriceSnapshot.precision() > 12) {
                throw new OrderFailure(400, "PRICE_PRECISION_EXCEEDED");
            }
            // Product.vatRate uses percentage points; supported values come from Analysis v3.0.
            if (vatRate == null
                    || !Set.of("0", "5", "8", "10")
                            .contains(vatRate.stripTrailingZeros().toPlainString())) {
                throw new OrderFailure(503, "VAT_CONFIGURATION_REQUIRED");
            }
            vatRate = vatRate.stripTrailingZeros();
            options = List.copyOf(options);
            if (options.stream().map(Option::optionItemId).distinct().count() != options.size()) {
                throw new OrderFailure(400, "DUPLICATE_OPTION");
            }
            VatCalculator.money(
                    unitPriceSnapshot.add(
                            options.stream()
                                    .map(Option::priceDeltaSnapshot)
                                    .reduce(BigDecimal.ZERO, BigDecimal::add)));
        }

        public BigDecimal gross(int quantity) {
            return VatCalculator.money(
                    unitPriceSnapshot
                            .add(
                                    options.stream()
                                            .map(Option::priceDeltaSnapshot)
                                            .reduce(BigDecimal.ZERO, BigDecimal::add))
                            .multiply(BigDecimal.valueOf(quantity)));
        }

        public boolean sameSale(Quote other) {
            return other != null
                    && variantId.equals(other.variantId)
                    && revision.equals(other.revision)
                    && unitPriceSnapshot.compareTo(other.unitPriceSnapshot) == 0
                    && vatRate.compareTo(other.vatRate) == 0
                    && prepAreaId.equals(other.prepAreaId)
                    && optionPricingKey(options).equals(optionPricingKey(other.options));
        }

        private static Set<Map.Entry<UUID, BigDecimal>> optionPricingKey(List<Option> opts) {
            var set = new HashSet<Map.Entry<UUID, BigDecimal>>();
            for (var opt : opts) {
                set.add(Map.entry(opt.optionItemId(), opt.priceDeltaSnapshot()));
            }
            return set;
        }
    }

    public record Item(
            UUID orderItemId,
            Quote quote,
            int quantity,
            String note,
            Progress status,
            UUID createdBy,
            Instant createdAt) {
        public Item {
            Objects.requireNonNull(orderItemId);
            Objects.requireNonNull(quote);
            Objects.requireNonNull(status);
            Objects.requireNonNull(createdBy);
            Objects.requireNonNull(createdAt);
            if (quantity < 1) {
                throw new OrderFailure(400, "INVALID_QUANTITY");
            }
            if (note != null && note.codePointCount(0, note.length()) > 200) {
                throw new OrderFailure(400, "NOTE_TOO_LONG");
            }
            quote.gross(quantity);
        }

        Item withProgress(Progress next) {
            return new Item(orderItemId, quote, quantity, note, next, createdBy, createdAt);
        }
    }

    public record Part(
            UUID partId,
            UUID orderItemId,
            UUID ticketId,
            UUID prepAreaId,
            int quantity,
            RecipeReferenceSet references) {
        public Part {
            Objects.requireNonNull(partId);
            Objects.requireNonNull(orderItemId);
            Objects.requireNonNull(ticketId);
            Objects.requireNonNull(prepAreaId);
            Objects.requireNonNull(references);
            if (quantity < 1) {
                throw new OrderFailure(400, "INVALID_QUANTITY");
            }
        }
    }

    public record Batch(
            UUID batchId,
            Instant committedAt,
            List<Part> parts,
            VatCalculator.Snapshot financialSnapshot) {
        public Batch {
            Objects.requireNonNull(batchId);
            Objects.requireNonNull(committedAt);
            parts = List.copyOf(parts);
            Objects.requireNonNull(financialSnapshot);
            if (parts.isEmpty()) {
                throw new OrderFailure(400, "EMPTY_SEND");
            }
        }
    }

    public record OpenShift(
            UUID shiftId,
            UUID tenantId,
            UUID branchId,
            String status,
            UUID deviceId,
            String deviceStatus) {
        public OpenShift(UUID shiftId, UUID tenantId, UUID branchId, String status) {
            this(shiftId, tenantId, branchId, status, null, null);
        }

        public void require(UUID tenant, UUID branch) {
            if (shiftId == null
                    || !tenant.equals(tenantId)
                    || !branch.equals(branchId)
                    || !"OPEN".equals(status)) {
                throw OrderFailure.conflict("INVALID_OPEN_SHIFT");
            }
        }
    }

    public record OrderDiscount(
            ManualDiscountCalculator.AdjustmentType type,
            BigDecimal requestedValue,
            String reason,
            BigDecimal basis,
            BigDecimal amountBeforeClamp,
            BigDecimal appliedAmount,
            boolean clamped,
            UUID createdBy,
            Instant createdAt) {}

    public record LineDiscount(
            UUID orderItemId,
            ManualDiscountCalculator.AdjustmentType type,
            BigDecimal requestedValue,
            String reason,
            BigDecimal basis,
            BigDecimal amountBeforeClamp,
            BigDecimal appliedAmount,
            BigDecimal allocatedOrderDiscount,
            BigDecimal totalDiscount,
            BigDecimal remainingGross,
            boolean clamped,
            UUID createdBy,
            Instant createdAt) {}

    public record ServiceFee(
            ServiceFeeCalculator.Mode mode,
            String policyVersion,
            BigDecimal rate,
            BigDecimal basis,
            String basisLabel,
            BigDecimal amount,
            Instant appliedAt) {}

    public record Payment(
            UUID paymentId,
            String paymentMethod,
            BigDecimal amount,
            String status,
            String transactionReference,
            UUID paidBy,
            Instant paidAt) {}

    private final UUID orderId, tenantId, branchId, shiftId, createdBy;
    private UUID tableId;
    private final Instant createdAt;
    private final Source source;
    private final Type orderType;
    private String queueNo;
    private TakeawayPolicy.QueueContext queueContext;
    private Status status;
    private boolean holdsTable;
    private VatCalculator.Snapshot paidSnapshot;
    private final LinkedHashMap<UUID, Item> items = new LinkedHashMap<>();
    private final List<Batch> batches = new ArrayList<>();
    private OrderDiscount orderDiscount;
    private final LinkedHashMap<UUID, LineDiscount> lineDiscounts = new LinkedHashMap<>();
    private ServiceFee serviceFee;
    private final List<Payment> payments = new ArrayList<>();

    public Order(
            UUID orderId,
            UUID tenantId,
            UUID branchId,
            OpenShift shift,
            UUID tableId,
            UUID actor,
            Instant now,
            Source source) {
        this(orderId, tenantId, branchId, shift, tableId, actor, now, source, Type.DINE_IN);
    }

    public Order(
            UUID orderId,
            UUID tenantId,
            UUID branchId,
            OpenShift shift,
            UUID tableId,
            UUID actor,
            Instant now,
            Source source,
            Type type) {
        this.orderId = Objects.requireNonNull(orderId);
        this.tenantId = Objects.requireNonNull(tenantId);
        this.branchId = Objects.requireNonNull(branchId);
        Objects.requireNonNull(shift).require(tenantId, branchId);
        this.shiftId = shift.shiftId();
        this.orderType = Objects.requireNonNull(type);
        if (type == Type.DINE_IN && tableId == null
                || type == Type.TAKEAWAY && (tableId != null || source != Source.POS)) {
            throw new OrderFailure(400, "INVALID_ORDER_TYPE_TABLE");
        }
        this.tableId = tableId;
        this.createdBy = Objects.requireNonNull(actor);
        this.createdAt = Objects.requireNonNull(now);
        this.source = Objects.requireNonNull(source);
        status = Status.DRAFT;
        holdsTable = type == Type.DINE_IN;
    }

    public UUID orderId() {
        return orderId;
    }

    public UUID tenantId() {
        return tenantId;
    }

    public UUID branchId() {
        return branchId;
    }

    public UUID shiftId() {
        return shiftId;
    }

    public UUID tableId() {
        return tableId;
    }

    public UUID createdBy() {
        return createdBy;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Source source() {
        return source;
    }

    public Type orderType() {
        return orderType;
    }

    public String queueNo() {
        return queueNo;
    }

    public TakeawayPolicy.QueueContext queueContext() {
        return queueContext;
    }

    public void assignQueue(String number, TakeawayPolicy.QueueContext context) {
        if (orderType != Type.TAKEAWAY
                || queueNo != null
                || number == null
                || !number.matches("[0-9]{3,10}")) {
            throw OrderFailure.conflict("QUEUE_ALREADY_ASSIGNED_OR_INVALID");
        }
        queueNo = number;
        queueContext = Objects.requireNonNull(context);
    }

    public boolean completed() {
        return status == Status.CANCELLED
                || !items.isEmpty()
                        && items.values().stream()
                                .allMatch(
                                        i ->
                                                i.status() == Progress.SERVED
                                                        || i.status() == Progress.CANCELLED);
    }

    public Status status() {
        return status;
    }

    public boolean holdsTable() {
        return holdsTable;
    }

    public VatCalculator.Snapshot paidSnapshot() {
        return paidSnapshot;
    }

    public List<Item> items() {
        return List.copyOf(items.values());
    }

    public List<Batch> batches() {
        return List.copyOf(batches);
    }

    /** Hydration only: the repository has already restricted the row by tenant and branch. */
    public static Order restore(
            UUID id,
            UUID tenant,
            UUID branch,
            UUID shift,
            UUID table,
            UUID actor,
            Instant created,
            Source source,
            Status status,
            boolean holds,
            List<Item> items,
            List<Batch> batches,
            VatCalculator.Snapshot paidSnapshot) {
        return restore(
                id,
                tenant,
                branch,
                shift,
                table,
                actor,
                created,
                source,
                status,
                holds,
                items,
                batches,
                paidSnapshot,
                Type.DINE_IN,
                null,
                null);
    }

    public static Order restore(
            UUID id,
            UUID tenant,
            UUID branch,
            UUID shift,
            UUID table,
            UUID actor,
            Instant created,
            Source source,
            Status status,
            boolean holds,
            List<Item> items,
            List<Batch> batches,
            VatCalculator.Snapshot paidSnapshot,
            Type type,
            String queueNo,
            TakeawayPolicy.QueueContext queueContext) {
        var order =
                new Order(
                        id,
                        tenant,
                        branch,
                        new OpenShift(shift, tenant, branch, "OPEN"),
                        table,
                        actor,
                        created,
                        source,
                        type);
        order.status = Objects.requireNonNull(status);
        order.holdsTable = holds;
        for (var item : items) {
            order.items.put(item.orderItemId(), item);
        }
        order.batches.addAll(batches);
        order.paidSnapshot = paidSnapshot;
        order.queueNo = queueNo;
        order.queueContext = queueContext;
        return order;
    }

    public static Order restore(
            UUID id,
            UUID tenant,
            UUID branch,
            UUID shift,
            UUID table,
            UUID actor,
            Instant created,
            Source source,
            Status status,
            boolean holds,
            List<Item> items,
            List<Batch> batches,
            VatCalculator.Snapshot paidSnapshot,
            Type type,
            String queueNo,
            TakeawayPolicy.QueueContext queueContext,
            OrderDiscount orderDiscount,
            List<LineDiscount> lineDiscounts,
            ServiceFee serviceFee,
            List<Payment> payments) {
        var order =
                restore(
                        id,
                        tenant,
                        branch,
                        shift,
                        table,
                        actor,
                        created,
                        source,
                        status,
                        holds,
                        items,
                        batches,
                        paidSnapshot,
                        type,
                        queueNo,
                        queueContext);
        order.orderDiscount = orderDiscount;
        if (lineDiscounts != null) {
            for (var ld : lineDiscounts) {
                order.lineDiscounts.put(ld.orderItemId(), ld);
            }
        }
        order.serviceFee = serviceFee;
        if (payments != null) {
            order.payments.addAll(payments);
        }
        return order;
    }

    public OrderDiscount orderDiscount() {
        return orderDiscount;
    }

    public List<LineDiscount> lineDiscounts() {
        return List.copyOf(lineDiscounts.values());
    }

    public ServiceFee serviceFee() {
        return serviceFee;
    }

    public List<Payment> payments() {
        return List.copyOf(payments);
    }

    public boolean hasCompletedPayment() {
        return payments.stream().anyMatch(p -> "COMPLETED".equals(p.status()));
    }

    public BigDecimal finalPayable() {
        return totals().gross().add(serviceFee != null ? serviceFee.amount() : BigDecimal.ZERO);
    }

    public BigDecimal paidTotal() {
        return payments.stream()
                .filter(p -> "COMPLETED".equals(p.status()))
                .map(Payment::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public BigDecimal balanceDue() {
        return finalPayable().subtract(paidTotal()).max(BigDecimal.ZERO);
    }

    public VatCalculator.Snapshot totals() {
        if (paidSnapshot != null) {
            return paidSnapshot;
        }
        var activeItems =
                items.values().stream().filter(i -> i.status() != Progress.CANCELLED).toList();
        if (lineDiscounts.isEmpty() && orderDiscount == null) {
            return VatCalculator.calculate(
                    activeItems.stream()
                            .map(
                                    i ->
                                            new VatCalculator.Basis(
                                                    i.orderItemId(),
                                                    i.quote().gross(i.quantity()),
                                                    i.quote().vatRate()))
                            .toList());
        }
        return VatCalculator.calculate(
                activeItems.stream()
                        .map(
                                i -> {
                                    var ld = lineDiscounts.get(i.orderItemId());
                                    BigDecimal remaining =
                                            ld != null
                                                    ? ld.remainingGross()
                                                    : i.quote().gross(i.quantity());
                                    return new VatCalculator.Basis(
                                            i.orderItemId(), remaining, i.quote().vatRate());
                                })
                        .toList());
    }

    public void add(Item item) {
        requireFinancialEdit();
        if (item.status() != Progress.DRAFT || items.containsKey(item.orderItemId())) {
            throw OrderFailure.conflict("INVALID_DRAFT_ITEM");
        }
        var all = new ArrayList<>(items.values());
        all.add(item);
        VatCalculator.calculate(
                all.stream()
                        .map(
                                i ->
                                        new VatCalculator.Basis(
                                                i.orderItemId(),
                                                i.quote().gross(i.quantity()),
                                                i.quote().vatRate()))
                        .toList());
        items.put(item.orderItemId(), item);
    }

    public void replace(Item item) {
        requireFinancialEdit();
        var old = requireItem(item.orderItemId());
        if (old.status() != Progress.DRAFT || item.status() != Progress.DRAFT) {
            throw OrderFailure.conflict("SENT_ITEM_IMMUTABLE");
        }
        var replacement =
                new Item(
                        item.orderItemId(),
                        item.quote(),
                        item.quantity(),
                        item.note(),
                        Progress.DRAFT,
                        old.createdBy(),
                        old.createdAt());
        var bases =
                items.values().stream()
                        .map(i -> i.orderItemId().equals(item.orderItemId()) ? replacement : i)
                        .map(
                                i ->
                                        new VatCalculator.Basis(
                                                i.orderItemId(),
                                                i.quote().gross(i.quantity()),
                                                i.quote().vatRate()))
                        .toList();
        VatCalculator.calculate(bases);
        items.put(item.orderItemId(), replacement);
    }

    public void remove(UUID itemId) {
        requireFinancialEdit();
        if (requireItem(itemId).status() != Progress.DRAFT) {
            throw OrderFailure.conflict("SENT_ITEM_IMMUTABLE");
        }
        items.remove(itemId);
    }

    /** All externally prepared results are checked before any in-memory mutation. */
    public Batch send(
            UUID batchId,
            Set<UUID> selected,
            Map<UUID, Quote> verified,
            Map<UUID, RecipeReferenceSet> references,
            Instant now) {
        return send(batchId, selected, verified, references, Map.of(), now);
    }

    /** Sends selected draft items, optionally applying branch-level US-39 prep area routing. */
    public Batch send(
            UUID batchId,
            Set<UUID> selected,
            Map<UUID, Quote> verified,
            Map<UUID, RecipeReferenceSet> references,
            Map<UUID, UUID> resolvedPrepAreas,
            Instant now) {
        if (status != Status.DRAFT && status != Status.PENDING && status != Status.PAID) {
            throw OrderFailure.conflict("ORDER_NOT_SENDABLE");
        }
        if (selected == null || selected.isEmpty()) {
            throw new OrderFailure(400, "EMPTY_SEND");
        }
        if (batches.stream().anyMatch(b -> b.batchId().equals(batchId))) {
            throw OrderFailure.conflict("DUPLICATE_BATCH");
        }
        Map<UUID, UUID> prepAreaOverrides = resolvedPrepAreas != null ? resolvedPrepAreas : Map.of();
        var tickets = new HashMap<UUID, UUID>();
        var parts = new ArrayList<Part>();
        for (UUID itemId : selected.stream().sorted().toList()) {
            var item = requireItem(itemId);
            if (item.status() != Progress.DRAFT) {
                throw OrderFailure.conflict("ITEM_ALREADY_SENT");
            }
            if (!item.quote().sameSale(verified.get(itemId))) {
                throw OrderFailure.conflict("PRICE_CONFIRMATION_REQUIRED");
            }
            var refs = references.get(itemId);
            if (refs == null) {
                throw new OrderFailure(503, "RECIPE_REFERENCE_REQUIRED");
            }
            refs.requireSelection(
                    item.quote().variantId(),
                    item.quote().options().stream().map(Option::optionItemId).toList());
            UUID targetPrepAreaId =
                    prepAreaOverrides.getOrDefault(itemId, item.quote().prepAreaId());
            parts.add(
                    new Part(
                            UUID.randomUUID(),
                            itemId,
                            tickets.computeIfAbsent(targetPrepAreaId, ignored -> UUID.randomUUID()),
                            targetPrepAreaId,
                            item.quantity(),
                            refs));
        }
        var snapshot =
                VatCalculator.calculate(
                        selected.stream()
                                .map(items::get)
                                .map(
                                        i ->
                                                new VatCalculator.Basis(
                                                        i.orderItemId(),
                                                        i.quote().gross(i.quantity()),
                                                        i.quote().vatRate()))
                                .toList());
        var batch = new Batch(batchId, now, parts, snapshot);
        for (UUID id : selected) {
            var item = items.get(id);
            items.put(
                    id,
                    new Item(
                            id,
                            status == Status.PAID ? item.quote() : verified.get(id),
                            item.quantity(),
                            item.note(),
                            Progress.QUEUED,
                            item.createdBy(),
                            item.createdAt()));
        }
        batches.add(batch);
        if (status == Status.DRAFT) {
            status = Status.PENDING;
        }
        return batch;
    }

    public void progress(UUID itemId, Progress next) {
        var item = requireItem(itemId);
        boolean allowed =
                item.status() == Progress.QUEUED && next == Progress.IN_PROGRESS
                        || item.status() == Progress.IN_PROGRESS && next == Progress.DONE
                        || item.status() == Progress.DONE && next == Progress.SERVED;
        if (!allowed) {
            throw OrderFailure.conflict("INVALID_KITCHEN_TRANSITION");
        }
        items.put(itemId, item.withProgress(next));
    }

    /** Called only by authenticated Payment integration after durable payment verification. */
    public void markPaid(BigDecimal verifiedPaidTotal) {
        if ((status != Status.DRAFT && status != Status.PENDING)
                || items.isEmpty()
                || totals().gross().compareTo(VatCalculator.money(verifiedPaidTotal)) != 0) {
            throw OrderFailure.conflict("PAYMENT_TOTAL_MISMATCH");
        }
        paidSnapshot = totals();
        status = Status.PAID;
    }

    public void applyDiscounts(
            ManualDiscountCalculator.AdjustmentInput orderAdj,
            List<ManualDiscountCalculator.LineAdjustment> lineAdjs,
            UUID actor,
            Instant now) {
        requireFinancialEdit();
        if (!payments.isEmpty()) {
            throw OrderFailure.conflict("CANNOT_MODIFY_DISCOUNT_AFTER_PAYMENT");
        }

        var lines =
                items.values().stream()
                        .filter(i -> i.status() != Progress.CANCELLED)
                        .map(
                                i -> {
                                    var options =
                                            i.quote().options().stream()
                                                    .map(
                                                            o ->
                                                                    new ManualDiscountCalculator
                                                                            .OptionInput(
                                                                            o.optionItemId(),
                                                                            o.priceDeltaSnapshot(),
                                                                            true))
                                                    .toList();
                                    return new ManualDiscountCalculator.LineInput(
                                            i.orderItemId(),
                                            i.quantity(),
                                            i.quote().unitPriceSnapshot(),
                                            true,
                                            options,
                                            true);
                                })
                        .toList();

        var input =
                new ManualDiscountCalculator.CalculationInput(
                        lines,
                        lineAdjs != null ? lineAdjs : List.of(),
                        orderAdj != null
                                ? new ManualDiscountCalculator.OrderAdjustment(orderAdj)
                                : null);
        var breakdown = ManualDiscountCalculator.calculate(input);

        lineDiscounts.clear();
        for (var lr : breakdown.lines()) {
            if (lr.lineAdjustment() != null || lr.allocatedOrderDiscount().signum() > 0) {
                var adjReq = lr.lineAdjustment() != null ? lr.lineAdjustment().request() : null;
                var type =
                        adjReq != null
                                ? adjReq.type()
                                : ManualDiscountCalculator.AdjustmentType.AMOUNT;
                var reqVal = adjReq != null ? adjReq.requestedValue() : BigDecimal.ZERO;
                var reason =
                        adjReq != null
                                ? adjReq.reason()
                                : (orderAdj != null ? orderAdj.reason() : "ORDER_DISCOUNT");
                var basis =
                        lr.lineAdjustment() != null
                                ? lr.lineAdjustment().basis()
                                : lr.eligibleGross();
                var beforeClamp =
                        lr.lineAdjustment() != null
                                ? lr.lineAdjustment().amountBeforeClamp()
                                : BigDecimal.ZERO;
                var applied =
                        lr.lineAdjustment() != null
                                ? lr.lineAdjustment().applied()
                                : BigDecimal.ZERO;
                boolean clamped = lr.lineAdjustment() != null && lr.lineAdjustment().clamped();
                lineDiscounts.put(
                        lr.orderItemId(),
                        new LineDiscount(
                                lr.orderItemId(),
                                type,
                                reqVal,
                                reason,
                                basis,
                                beforeClamp,
                                applied,
                                lr.allocatedOrderDiscount(),
                                lr.totalDiscount(),
                                lr.remainingGross(),
                                clamped,
                                actor,
                                now));
            }
        }

        if (breakdown.orderDiscountEvaluation() != null) {
            var oe = breakdown.orderDiscountEvaluation();
            orderDiscount =
                    new OrderDiscount(
                            oe.request().type(),
                            oe.request().requestedValue(),
                            oe.request().reason(),
                            oe.basis(),
                            oe.amountBeforeClamp(),
                            oe.applied(),
                            oe.clamped(),
                            actor,
                            now);
        } else {
            orderDiscount = null;
        }

        if (serviceFee != null && serviceFee.mode() == ServiceFeeCalculator.Mode.ENABLED) {
            var feeResult =
                    ServiceFeeCalculator.calculate(
                            new ServiceFeeCalculator.FeeInput(
                                    orderType == Type.DINE_IN
                                            ? ServiceFeeCalculator.OrderType.DINE_IN
                                            : ServiceFeeCalculator.OrderType.TAKEAWAY,
                                    ServiceFeeCalculator.Mode.ENABLED,
                                    serviceFee.policyVersion(),
                                    serviceFee.rate(),
                                    breakdown.merchandiseGrossAfterDiscount(),
                                    serviceFee.basisLabel()));
            serviceFee =
                    new ServiceFee(
                            serviceFee.mode(),
                            serviceFee.policyVersion(),
                            serviceFee.rate(),
                            breakdown.merchandiseGrossAfterDiscount(),
                            serviceFee.basisLabel(),
                            feeResult.amount().orElse(BigDecimal.ZERO),
                            now);
        }
    }

    public void applyServiceFee(
            ServiceFeeCalculator.Mode mode,
            String policyVersion,
            BigDecimal rate,
            String basisLabel,
            Instant now) {
        requireFinancialEdit();
        if (!payments.isEmpty()) {
            throw OrderFailure.conflict("CANNOT_MODIFY_FEE_AFTER_PAYMENT");
        }
        BigDecimal basis = totals().gross();
        var feeResult =
                ServiceFeeCalculator.calculate(
                        new ServiceFeeCalculator.FeeInput(
                                orderType == Type.DINE_IN
                                        ? ServiceFeeCalculator.OrderType.DINE_IN
                                        : ServiceFeeCalculator.OrderType.TAKEAWAY,
                                mode,
                                policyVersion,
                                rate,
                                basis,
                                basisLabel));
        serviceFee =
                new ServiceFee(
                        mode,
                        policyVersion,
                        rate,
                        basis,
                        basisLabel,
                        feeResult.amount().orElse(BigDecimal.ZERO),
                        now);
    }

    public Payment recordPayment(
            UUID paymentId,
            String paymentMethod,
            BigDecimal amount,
            String reference,
            UUID actor,
            Instant now) {
        if (status != Status.DRAFT && status != Status.PENDING) {
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED");
        }
        if (items.isEmpty()) {
            throw OrderFailure.conflict("EMPTY_ORDER_CANNOT_BE_PAID");
        }
        if (amount == null || amount.signum() <= 0) {
            throw new OrderFailure(400, "INVALID_PAYMENT_AMOUNT");
        }
        if (!Set.of("CASH", "VIETQR", "CARD", "OTHER")
                .contains(paymentMethod == null ? "" : paymentMethod)) {
            throw new OrderFailure(400, "INVALID_PAYMENT_METHOD");
        }
        if (("CARD".equals(paymentMethod) || "OTHER".equals(paymentMethod))
                && (reference == null || reference.isBlank()
                        || reference.codePointCount(0, reference.length()) > 128)) {
            throw new OrderFailure(400, "INVALID_TRANSACTION_REFERENCE");
        }
        amount = VatCalculator.money(amount);

        BigDecimal totalPayable = finalPayable();
        BigDecimal priorPaid = paidTotal();
        BigDecimal remaining = totalPayable.subtract(priorPaid);

        if (amount.compareTo(remaining) > 0) {
            throw OrderFailure.conflict("PAYMENT_EXCEEDS_REMAINING_TOTAL");
        }

        var payment =
                new Payment(paymentId, paymentMethod, amount, "COMPLETED", reference, actor, now);
        payments.add(payment);

        BigDecimal newPaid = priorPaid.add(amount);
        if (newPaid.compareTo(totalPayable) >= 0) {
            paidSnapshot = totals();
            status = Status.PAID;
            // Settlement preserves the claim; an explicit lifecycle operation releases it.
        }
        return payment;
    }

    /** Called after checking the exact Kitchen facts and consuming any required decision. */
    public void applySentChange(
            UUID line,
            SentItemChange.Decision decision,
            SentItemChange.Reason reason,
            String note,
            Item replacement,
            UUID actor,
            UUID reviewer) {
        requireFinancialEdit();
        var current = requireItem(line);
        if (status != Status.PENDING || current.status() == Progress.DRAFT
                || current.status() == Progress.SERVED || current.status() == Progress.CANCELLED) {
            throw OrderFailure.conflict("ITEM_NOT_EDITABLE");
        }
        if (reason == null || actor == null || decision == null) {
            throw new OrderFailure(400, "ITEM_CHANGE_INPUT_REQUIRED");
        }
        boolean started = decision.independentPin()
                || current.status() == Progress.IN_PROGRESS || current.status() == Progress.DONE;
        if (started && (reviewer == null || reviewer.equals(actor))) {
            throw new OrderFailure(403, "INDEPENDENT_APPROVER_REQUIRED");
        }
        if (decision.operation() == SentItemChange.Operation.NOTE) {
            if (started || replacement != null) {
                throw OrderFailure.conflict("PREPARATION_CHANGED");
            }
            items.put(
                    line,
                    new Item(
                            line, current.quote(), current.quantity(), note, current.status(),
                            current.createdBy(), current.createdAt()));
            return;
        }
        if (orderDiscount != null || !lineDiscounts.isEmpty() || serviceFee != null) {
            throw OrderFailure.conflict("ITEM_ADJUSTMENT_ALLOCATION_REQUIRED");
        }
        if (decision.operation() == SentItemChange.Operation.REPLACE) {
            if (replacement == null || items.containsKey(replacement.orderItemId())
                    || replacement.status() != Progress.DRAFT || !actor.equals(replacement.createdBy())
                    || !current.quote().variantId().equals(replacement.quote().variantId())) {
                throw OrderFailure.conflict("INVALID_REPLACEMENT");
            }
        } else if (replacement != null || decision.operation() != SentItemChange.Operation.CANCEL) {
            throw OrderFailure.conflict("INVALID_REPLACEMENT");
        }
        items.put(line, current.withProgress(Progress.CANCELLED));
        if (replacement != null) {
            items.put(replacement.orderItemId(), replacement);
            try {
                totals();
            } catch (RuntimeException failed) {
                items.remove(replacement.orderItemId());
                items.put(line, current);
                throw failed;
            }
        } else {
            closeIfAllItemsCancelled();
        }
    }

    public void closeIfAllItemsCancelled() {
        requireFinancialEdit();
        if (!items.isEmpty() && items.values().stream().allMatch(row -> row.status() == Progress.CANCELLED)) {
            status = Status.CANCELLED;
            holdsTable = false;
        }
    }

    public void cancelItem(UUID itemId, String reason, UUID actor, boolean isManager) {
        requireFinancialEdit();
        var item = requireItem(itemId);
        if (item.status() == Progress.CANCELLED) {
            throw OrderFailure.conflict("ITEM_ALREADY_CANCELLED");
        }
        if (item.status() == Progress.SERVED) {
            throw OrderFailure.conflict("SERVED_ITEM_CANNOT_BE_CANCELLED");
        }
        if ((item.status() == Progress.IN_PROGRESS || item.status() == Progress.DONE)
                && !isManager) {
            throw OrderFailure.conflict("MANAGER_APPROVAL_REQUIRED_FOR_COOKED_ITEM");
        }
        items.put(itemId, item.withProgress(Progress.CANCELLED));

        if (orderDiscount != null || !lineDiscounts.isEmpty()) {
            lineDiscounts.remove(itemId);
            applyDiscounts(
                    orderDiscount != null
                            ? new ManualDiscountCalculator.AdjustmentInput(
                                    orderDiscount.type(),
                                    orderDiscount.requestedValue(),
                                    orderDiscount.reason())
                            : null,
                    lineDiscounts.values().stream()
                            .map(
                                    ld ->
                                            new ManualDiscountCalculator.LineAdjustment(
                                                    ld.orderItemId(),
                                                    new ManualDiscountCalculator.AdjustmentInput(
                                                            ld.type(),
                                                            ld.requestedValue(),
                                                            ld.reason())))
                            .toList(),
                    actor,
                    Instant.now());
        }
    }

    public void moveTable(UUID newTableId) {
        if (orderType != Type.DINE_IN || !holdsTable) {
            throw OrderFailure.conflict("CANNOT_MOVE_NON_DINE_IN_OR_RELEASED_ORDER");
        }
        if (tableId != null && tableId.equals(newTableId)) {
            throw OrderFailure.conflict("TARGET_TABLE_SAME_AS_CURRENT");
        }
        requireOpenFinancialState(); // Moving a table does not change the amount owed.
        this.tableId = newTableId;
    }

    public void releaseTable() {
        if (!holdsTable) {
            return;
        }
        holdsTable = false;
    }

    public void discardDraft() {
        requireFinancialEdit();
        if (status != Status.DRAFT || !batches.isEmpty()) {
            throw OrderFailure.conflict("ONLY_DRAFT_CAN_BE_DISCARDED");
        }
        status = Status.CANCELLED;
        holdsTable = false;
    }

    public void refund(String reason) {
        refund(reason, false);
    }

    public void refund(String reason, boolean partial) {
        if (status != Status.PAID && status != Status.PARTIALLY_REFUNDED) {
            throw OrderFailure.conflict("ORDER_NOT_REFUNDABLE");
        }
        if (reason == null || reason.isBlank() || reason.length() > 500) {
            throw new OrderFailure(400, "INVALID_REFUND_REASON");
        }
        status = partial ? Status.PARTIALLY_REFUNDED : Status.REFUNDED;
        holdsTable = false;
    }

    private Item requireItem(UUID id) {
        var item = items.get(id);
        if (item == null) {
            throw new OrderFailure(404, "RESOURCE_NOT_FOUND");
        }
        return item;
    }

    private void requireFinancialEdit() {
        requireOpenFinancialState();
        if (hasCompletedPayment()) {
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED_AFTER_PAYMENT");
        }
    }

    private void requireOpenFinancialState() {
        if (status != Status.DRAFT && status != Status.PENDING) {
            throw OrderFailure.conflict("FINANCIAL_DATA_LOCKED");
        }
    }
}
