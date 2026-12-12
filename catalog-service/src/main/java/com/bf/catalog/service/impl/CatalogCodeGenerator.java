package com.bf.catalog.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.function.Predicate;

/**
 * Atomic per-tenant business code generator backed by PostgreSQL UPSERT.
 * Prevents duplicate code race conditions under concurrency and across soft-deletes.
 */
@Component
@RequiredArgsConstructor
public class CatalogCodeGenerator {

    private static final String UPSERT_NEXT_SQL = """
            INSERT INTO tenant_code_sequences (scope_id, entity_type, current_value)
            VALUES (?, ?, 1)
            ON CONFLICT (scope_id, entity_type)
            DO UPDATE SET current_value = tenant_code_sequences.current_value + 1
            RETURNING current_value
            """;

    private final JdbcTemplate jdbcTemplate;

    public String nextUniqueCode(UUID scopeId, String entityType, String prefix, int padWidth, Predicate<String> existsCheck) {
        for (int attempt = 0; attempt < 20; attempt++) {
            Long next = jdbcTemplate.queryForObject(UPSERT_NEXT_SQL, Long.class, scopeId, entityType);
            long seq = next != null ? next : 1L;
            String candidate = String.format("%s-%0" + padWidth + "d", prefix, seq);
            if (!existsCheck.test(candidate)) {
                return candidate;
            }
        }
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }
}
