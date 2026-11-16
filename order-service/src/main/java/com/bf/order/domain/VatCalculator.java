package com.bf.order.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/** VAT-inclusive VND, rounded once per invoice/rate group (D08-01). */
public final class VatCalculator {
    public static final String RULE = "INCLUSIVE_RATE_GROUP_HALF_UP_VND_V1";
    private static final BigDecimal LIMIT = new BigDecimal("99999999999999");
    private VatCalculator() {}

    /** gross is the validated amount after any authorised adjustments, never browser totals. */
    public record Basis(UUID orderItemId, BigDecimal gross, BigDecimal vatRate) {
        public Basis {
            Objects.requireNonNull(orderItemId);
            gross = money(gross);
            if (vatRate == null || vatRate.signum() < 0 || vatRate.compareTo(new BigDecimal("100")) > 0)
                throw new OrderFailure(400, "INVALID_VAT_RATE");
            vatRate = vatRate.stripTrailingZeros();
        }
    }
    public record Allocation(UUID orderItemId, BigDecimal gross, BigDecimal net, BigDecimal vat) {}
    public record Group(BigDecimal vatRate, BigDecimal gross, BigDecimal net, BigDecimal vat,
                        String roundingRule, List<Allocation> lines) {
        public Group { lines = List.copyOf(lines); }
    }
    public record Snapshot(String roundingRule, List<Group> groups, BigDecimal gross,
                           BigDecimal net, BigDecimal vat) {
        public Snapshot { groups = List.copyOf(groups); }
    }

    public static Snapshot calculate(List<Basis> lines) {
        Objects.requireNonNull(lines);
        var ids = new HashSet<UUID>();
        var byRate = new TreeMap<BigDecimal, List<Basis>>();
        for (var line : lines) {
            if (!ids.add(line.orderItemId())) throw new OrderFailure(400, "DUPLICATE_ORDER_ITEM");
            byRate.computeIfAbsent(line.vatRate(), ignored -> new ArrayList<>()).add(line);
        }
        var groups = new ArrayList<Group>();
        for (var entry : byRate.entrySet()) {
            var basis = entry.getValue();
            basis.sort(Comparator.comparing(b -> b.orderItemId().toString()));
            BigDecimal gross = money(basis.stream().map(Basis::gross).reduce(BigDecimal.ZERO, BigDecimal::add));
            BigDecimal rate = entry.getKey().movePointLeft(2); // Product.vatRate is a percentage, e.g. 8 means 8%.
            // Round VAT itself, not net first: these differ at an exact .5 boundary.
            BigDecimal vat = gross.multiply(rate).divide(BigDecimal.ONE.add(rate), 0, RoundingMode.HALF_UP);
            record Share(Basis basis, BigDecimal floor, BigDecimal remainder) {}
            var shares = new ArrayList<Share>();
            BigDecimal floors = BigDecimal.ZERO;
            for (var line : basis) {
                BigDecimal numerator = line.gross().multiply(vat);
                BigDecimal floor = gross.signum() == 0 ? BigDecimal.ZERO : numerator.divide(gross, 0, RoundingMode.DOWN);
                BigDecimal remainder = gross.signum() == 0 ? BigDecimal.ZERO : numerator.remainder(gross);
                shares.add(new Share(line, floor, remainder));
                floors = floors.add(floor);
            }
            int remaining = vat.subtract(floors).intValueExact();
            shares.sort(Comparator.comparing(Share::remainder).reversed()
                    .thenComparing(s -> s.basis().orderItemId().toString()));
            var allocations = new ArrayList<Allocation>();
            for (int i = 0; i < shares.size(); i++) {
                var share = shares.get(i);
                BigDecimal allocated = share.floor().add(i < remaining ? BigDecimal.ONE : BigDecimal.ZERO);
                allocations.add(new Allocation(share.basis().orderItemId(), share.basis().gross(),
                        share.basis().gross().subtract(allocated), allocated));
            }
            allocations.sort(Comparator.comparing(a -> a.orderItemId().toString()));
            groups.add(new Group(entry.getKey(), gross, gross.subtract(vat), vat, RULE, allocations));
        }
        BigDecimal gross = money(groups.stream().map(Group::gross).reduce(BigDecimal.ZERO, BigDecimal::add));
        BigDecimal vat = groups.stream().map(Group::vat).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Snapshot(RULE, groups, gross, gross.subtract(vat), vat);
    }

    public static BigDecimal money(BigDecimal value) {
        if (value == null || value.signum() < 0 || value.compareTo(LIMIT) > 0)
            throw new OrderFailure(400, "INVALID_MONEY");
        try { return value.setScale(0, RoundingMode.UNNECESSARY); }
        catch (ArithmeticException ex) { throw new OrderFailure(400, "INVALID_MONEY"); }
    }
}
