package com.bf.auth.repository.specification;

import com.bf.auth.entity.PlatformAuditLog;
import com.bf.auth.entity.enums.AuditAction;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class PlatformAuditLogSpecification {

    private PlatformAuditLogSpecification() {}

    public static Specification<PlatformAuditLog> withFilters(
            AuditAction action,
            UUID targetTenantId,
            UUID adminId,
            Instant fromDate,
            Instant toDate
    ) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (action != null) {
                predicates.add(cb.equal(root.get("action"), action));
            }
            if (targetTenantId != null) {
                predicates.add(cb.equal(root.get("targetTenantId"), targetTenantId));
            }
            if (adminId != null) {
                predicates.add(cb.equal(root.get("adminId"), adminId));
            }
            if (fromDate != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), fromDate));
            }
            if (toDate != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), toDate));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }
}

