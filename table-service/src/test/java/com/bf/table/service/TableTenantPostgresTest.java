package com.bf.table.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.dto.request.CreateAreaRequest;
import com.bf.table.dto.request.CreateTableRequest;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "TABLE_RLS_TEST_PORT", matches = "[1-9][0-9]{0,4}")
class TableTenantPostgresTest {
    @Autowired private TableService tables;
    @Autowired private AreaService areas;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;
    @MockitoBean private StringRedisTemplate redis;
    @MockitoBean private TableRealtimePublisher publisher;

    private final UUID branch = UUID.randomUUID();

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry properties) {
        String run = System.getenv("TABLE_RLS_TEST_RUN");
        if (run == null || !run.matches("[a-f0-9]{32}")) {
            throw new IllegalStateException("Requires an isolated Table PostgreSQL fixture");
        }
        String url = "jdbc:postgresql://127.0.0.1:"
                + System.getenv("TABLE_RLS_TEST_PORT") + "/table_test_" + run;
        properties.add("spring.datasource.url", () -> url);
        // Flyway holds its own lock connection while applying migrations.
        properties.add("spring.flyway.url", () -> url);
        properties.add("spring.flyway.user", () -> "table_test");
        properties.add("spring.flyway.password", () -> System.getenv("TABLE_RLS_TEST_PASSWORD"));
        properties.add("spring.datasource.username", () -> "table_test");
        properties.add("spring.datasource.password", () -> System.getenv("TABLE_RLS_TEST_PASSWORD"));
        properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        properties.add("spring.datasource.hikari.maximum-pool-size", () -> 1);
        properties.add("spring.flyway.enabled", () -> true);
        properties.add("spring.jpa.hibernate.ddl-auto", () -> "none");
    }

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
    }

    @Test
    void scopesReadsAndWritesAcrossTenantsOnOnePooledConnection() {
        assertThat(jdbc.queryForObject(
                "select row_security_active('areas') and row_security_active('tables')", Boolean.class)).isTrue();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        use(first);
        UUID firstTable = create("First");
        use(second);
        assertThat(tables.getOverview(branch).areas()).isEmpty();
        UUID secondTable = create("Second");
        verifyOnly(secondTable, firstTable);
        use(first);
        verifyOnly(firstTable, secondTable);
    }

    private void use(UUID tenant) {
        TenantContextHolder.setTenantId(tenant);
        TenantContextHolder.setBranchId(branch);
    }

    private UUID create(String name) {
        var area = areas.createArea(new CreateAreaRequest("A", name, 1), branch);
        return tables.createTable(new CreateTableRequest(area.id(), "T", name, 4, 0, 0), branch).id();
    }

    private void verifyOnly(UUID own, UUID other) {
        var overview = tables.getOverview(branch);
        assertThat(overview.totalTables()).isEqualTo(1L);
        assertThat(overview.areas()).singleElement().satisfies(area ->
                assertThat(area.tables()).singleElement().satisfies(table -> assertThat(table.id()).isEqualTo(own)));
        transactions.executeWithoutResult(status -> {
            assertThat(jdbc.update("update tables set capacity = 6 where id = ?", other)).isZero();
            assertThat(jdbc.update("update tables set capacity = 6 where id = ?", own)).isOne();
        });
    }
}
