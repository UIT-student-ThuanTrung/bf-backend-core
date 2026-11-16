package com.bf.order.domain;

import java.time.*;
import java.util.*;

/** Branch-owned policy. There is deliberately no timezone, cutoff or enabled fallback. */
public record TakeawayPolicy(UUID tenantId, UUID branchId, boolean takeawayEnabled,
        String timezone, LocalTime businessDayStart, long queueStart, long queueLimit,
        String revision, Instant validFrom, Instant validUntil,
        boolean contactPolicyPublished, Integer contactRetentionDays) {
    public static final long MAX_QUEUE_NUMBER = 9_999_999_999L;
    public TakeawayPolicy {
        try {
            Objects.requireNonNull(tenantId); Objects.requireNonNull(branchId);
            ZoneId.of(timezone); Objects.requireNonNull(businessDayStart);
            if (businessDayStart.getNano() != 0 || businessDayStart.getSecond() != 0
                    || queueStart < 1 || queueLimit < queueStart || queueLimit > MAX_QUEUE_NUMBER
                    || revision == null || revision.isBlank() || revision.length()>200 || validFrom == null || validUntil == null
                    || !validUntil.isAfter(validFrom))
                throw new IllegalArgumentException();
        } catch (IllegalArgumentException | NullPointerException | DateTimeException ex) {
            throw new OrderFailure(503, "INVALID_BRANCH_POLICY");
        }
    }
    public void requireScope(UUID tenant, UUID branch, Instant now) {
        if (!tenantId.equals(tenant) || !branchId.equals(branch)) throw new OrderFailure(503, "INVALID_BRANCH_POLICY");
        if (now.isBefore(validFrom) || !now.isBefore(validUntil)) throw new OrderFailure(503, "BRANCH_POLICY_EXPIRED");
    }
    public QueueContext queueContext(UUID tenant, UUID branch, Instant now) {
        requireScope(tenant, branch, now);
        if (!takeawayEnabled) throw OrderFailure.conflict("TAKEAWAY_DISABLED");
        ZoneId zone = ZoneId.of(timezone);
        LocalDate localDate = now.atZone(zone).toLocalDate();
        // atZone resolves overlaps to the earlier offset and gaps to the next valid instant.
        Instant boundary = localDate.atTime(businessDayStart).atZone(zone).toInstant();
        LocalDate day = now.isBefore(boundary) ? localDate.minusDays(1) : localDate;
        return new QueueContext(day, timezone, businessDayStart, revision, now);
    }
    public int requireContactRetention(UUID tenant, UUID branch, Instant now) {
        requireScope(tenant, branch, now);
        if (!contactPolicyPublished) throw OrderFailure.conflict("CONTACT_COLLECTION_DISABLED");
        if (contactRetentionDays == null || contactRetentionDays < 1 || contactRetentionDays > 7)
            throw new OrderFailure(503, "CONTACT_POLICY_INVALID");
        return contactRetentionDays;
    }
    public record QueueContext(LocalDate businessDate, String timezone, LocalTime businessDayStart,
                               String policyRevision, Instant assignedAt) {}
}
