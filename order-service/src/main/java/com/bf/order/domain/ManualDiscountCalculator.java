package com.bf.order.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import static com.bf.order.domain.CalculationNumbers.*;
import static com.bf.order.domain.PricingCalculationFailure.Code.*;

/** M30-A1..A4: detached arithmetic only. No VAT, final billing, policy or approval decision. */
public final class ManualDiscountCalculator {
    public static final String RULE = "LINE_THEN_ORDER_HALF_UP_VND_LARGEST_REMAINDER_UUID_V1";
    private ManualDiscountCalculator() {}

    public enum AdjustmentType { PERCENT, AMOUNT }

    public record AdjustmentInput(AdjustmentType type, BigDecimal requestedValue, String reason) {
        public AdjustmentInput {
            required(type);
            requestedValue = decimal(requestedValue, type == AdjustmentType.PERCENT ? 10 : 14, 2, false);
            reason = text(reason);
        }
    }

    public record OptionInput(UUID optionItemId, BigDecimal priceDeltaSnapshot, boolean discountEligible) {
        public OptionInput {
            required(optionItemId);
            priceDeltaSnapshot = decimal(priceDeltaSnapshot, 12, 0, true);
        }
    }

    public record LineInput(UUID orderItemId, int quantity, BigDecimal unitPriceSnapshot,
                            boolean sizeDiscountEligible, List<OptionInput> options,
                            boolean orderDiscountEligible) {
        public LineInput {
            required(orderItemId);
            if (quantity < 1) fail(INVALID_INPUT);
            unitPriceSnapshot = decimal(unitPriceSnapshot, 12, 0, false);
            required(options);
            var ids = new HashSet<UUID>();
            for (var option : options) {
                required(option);
                if (!ids.add(option.optionItemId())) fail(DUPLICATE_ID);
            }
            options = List.copyOf(options);
        }
    }

    public record LineAdjustment(UUID orderItemId, AdjustmentInput adjustment) {
        public LineAdjustment { required(orderItemId); required(adjustment); }
    }

    public record OrderAdjustment(AdjustmentInput adjustment) {
        public OrderAdjustment { required(adjustment); }
    }

    /** Null orderAdjustment is absence, distinct from an explicit zero-valued request. */
    public record CalculationInput(List<LineInput> lines, List<LineAdjustment> lineAdjustments,
                                   OrderAdjustment orderAdjustment) {
        public CalculationInput {
            required(lines); required(lineAdjustments);
            lines.forEach(CalculationNumbers::required);
            lineAdjustments.forEach(CalculationNumbers::required);
            lines = List.copyOf(lines);
            lineAdjustments = List.copyOf(lineAdjustments);
        }
    }

    /** Requested input survives clamp. This carries no within-limit/approved assertion. */
    public record AdjustmentEvaluation(AdjustmentInput request, BigDecimal basis,
                                       BigDecimal amountBeforeClamp, BigDecimal applied,
                                       boolean clamped) {}

    /** Null lineAdjustment means absent, not an authorized deletion. */
    public record LineResult(UUID orderItemId, BigDecimal originalGross, BigDecimal eligibleGross,
                             AdjustmentEvaluation lineAdjustment, BigDecimal allocatedOrderDiscount,
                             BigDecimal totalDiscount, BigDecimal remainingGross) {}

    public record DiscountBreakdown(String roundingRule, List<LineResult> lines,
                                    BigDecimal merchandiseGrossBeforeDiscount, BigDecimal lineDiscountTotal,
                                    AdjustmentEvaluation orderDiscountEvaluation, BigDecimal discountTotal,
                                    BigDecimal merchandiseGrossAfterDiscount) {
        public DiscountBreakdown { lines = List.copyOf(lines); }
    }

    private record Prepared(LineInput line, BigDecimal gross, BigDecimal eligible,
                            AdjustmentEvaluation evaluation, BigDecimal lineDiscount, BigDecimal remainder) {}
    private record Share(UUID id, BigDecimal floor, BigDecimal remainder) {}

    public static DiscountBreakdown calculate(CalculationInput input) {
        required(input);
        var lines = new TreeMap<UUID, LineInput>(Comparator.comparing(UUID::toString));
        for (var line : input.lines()) {
            if (lines.putIfAbsent(line.orderItemId(), line) != null) fail(DUPLICATE_ID);
        }
        var adjustments = new HashMap<UUID, AdjustmentInput>();
        for (var adjustment : input.lineAdjustments()) {
            if (!lines.containsKey(adjustment.orderItemId())) fail(UNKNOWN_ADJUSTMENT_TARGET);
            if (adjustments.putIfAbsent(adjustment.orderItemId(), adjustment.adjustment()) != null) fail(DUPLICATE_ID);
        }

        var prepared = new ArrayList<Prepared>();
        BigDecimal grossTotal = BigDecimal.ZERO;
        BigDecimal lineTotal = BigDecimal.ZERO;
        BigDecimal orderBasis = BigDecimal.ZERO;
        for (var line : lines.values()) {
            BigDecimal gross = line.unitPriceSnapshot();
            BigDecimal eligible = line.sizeDiscountEligible() ? gross : BigDecimal.ZERO;
            for (var option : line.options()) {
                gross = gross.add(option.priceDeltaSnapshot());
                if (option.discountEligible()) eligible = eligible.add(option.priceDeltaSnapshot());
            }
            gross = gross.multiply(BigDecimal.valueOf(line.quantity()));
            eligible = eligible.multiply(BigDecimal.valueOf(line.quantity()));
            if (gross.signum() < 0 || eligible.signum() < 0 || eligible.compareTo(gross) > 0)
                fail(INVALID_ELIGIBLE_BASIS);
            gross = money(gross); eligible = money(eligible);
            var evaluation = evaluate(eligible, adjustments.get(line.orderItemId()));
            BigDecimal discount = evaluation == null ? BigDecimal.ZERO : evaluation.applied();
            BigDecimal remainder = eligible.subtract(discount);
            grossTotal = money(grossTotal.add(gross));
            lineTotal = money(lineTotal.add(discount));
            if (line.orderDiscountEligible()) orderBasis = money(orderBasis.add(remainder));
            prepared.add(new Prepared(line, gross, eligible, evaluation, discount, remainder));
        }

        var orderEvaluation = evaluate(orderBasis,
                input.orderAdjustment() == null ? null : input.orderAdjustment().adjustment());
        BigDecimal orderDiscount = orderEvaluation == null ? BigDecimal.ZERO : orderEvaluation.applied();
        var shares = new ArrayList<Share>();
        BigDecimal floors = BigDecimal.ZERO;
        for (var line : prepared) {
            if (!line.line().orderDiscountEligible()) continue;
            BigDecimal numerator = orderDiscount.multiply(line.remainder());
            BigDecimal floor = orderBasis.signum() == 0 ? BigDecimal.ZERO
                    : numerator.divide(orderBasis, 0, RoundingMode.DOWN);
            BigDecimal remainder = orderBasis.signum() == 0 ? BigDecimal.ZERO : numerator.remainder(orderBasis);
            floors = floors.add(floor);
            shares.add(new Share(line.line().orderItemId(), floor, remainder));
        }
        shares.sort(Comparator.comparing(Share::remainder).reversed().thenComparing(s -> s.id().toString()));
        int remaining = orderDiscount.subtract(floors).intValueExact();
        var allocation = new HashMap<UUID, BigDecimal>();
        for (int i = 0; i < shares.size(); i++) {
            var share = shares.get(i);
            allocation.put(share.id(), share.floor().add(i < remaining ? BigDecimal.ONE : BigDecimal.ZERO));
        }
        var results = new ArrayList<LineResult>();
        for (var line : prepared) {
            BigDecimal allocated = allocation.getOrDefault(line.line().orderItemId(), BigDecimal.ZERO);
            BigDecimal total = money(line.lineDiscount().add(allocated));
            results.add(new LineResult(line.line().orderItemId(), line.gross(), line.eligible(), line.evaluation(),
                    allocated, total, money(line.gross().subtract(total))));
        }
        BigDecimal total = money(lineTotal.add(orderDiscount));
        return new DiscountBreakdown(RULE, results, grossTotal, lineTotal, orderEvaluation, total,
                money(grossTotal.subtract(total)));
    }

    private static AdjustmentEvaluation evaluate(BigDecimal basis, AdjustmentInput request) {
        if (request == null) return null;
        BigDecimal raw = request.type() == AdjustmentType.PERCENT ? percentage(basis, request.requestedValue())
                : request.requestedValue().setScale(0, RoundingMode.HALF_UP);
        boolean clamped = raw.compareTo(basis) > 0 || (request.type() == AdjustmentType.PERCENT
                && request.requestedValue().compareTo(new BigDecimal("100")) > 0);
        return new AdjustmentEvaluation(request, basis, raw, money(raw.min(basis)), clamped);
    }
}
