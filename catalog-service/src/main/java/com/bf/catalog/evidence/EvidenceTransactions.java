package com.bf.catalog.evidence;

import java.sql.SQLException;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** JDBC transaction-local RLS scope and storage retries, with a fresh transaction per attempt. */
@Component
public class EvidenceTransactions {
    private static final Set<String> RETRYABLE_STATES = Set.of("40001", "40P01", "23505");

    private final JdbcTemplate jdbc;
    private final EvidenceSettings settings;
    private final DataSourceTransactionManager manager;

    public EvidenceTransactions(JdbcTemplate jdbc, EvidenceSettings settings) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.manager = new DataSourceTransactionManager(Objects.requireNonNull(jdbc.getDataSource()));
    }

    <T> T readCommitted(EvidenceSettings.Scope scope, Supplier<T> action) {
        return execute(scope, TransactionDefinition.ISOLATION_READ_COMMITTED, action);
    }

    <T> T repeatableRead(EvidenceSettings.Scope scope, Supplier<T> action) {
        return execute(scope, TransactionDefinition.ISOLATION_REPEATABLE_READ, action);
    }

    private <T> T execute(EvidenceSettings.Scope scope, int isolation, Supplier<T> action) {
        // The configured budget counts the initial attempt; absent means no automatic retry.
        int attempts = settings.storageAttempts() == null ? 1 : settings.storageAttempts();
        if (attempts < 1) throw new EvidenceFailure(503, "RETRYABLE_STORAGE_FAILURE");
        for (int attempt = 0; attempt < attempts; attempt++) {
            try {
                var transaction = new TransactionTemplate(manager);
                transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                transaction.setIsolationLevel(isolation);
                return transaction.execute(status -> {
                    jdbc.queryForObject("select set_config('bf.evidence_tenant',?,true)", String.class,
                            scope.tenantId().toString());
                    jdbc.queryForObject("select set_config('bf.evidence_branch',?,true)", String.class,
                            scope.branchId().toString());
                    return action.get();
                });
            } catch (DataAccessException exception) {
                String state = sqlState(exception);
                if (!RETRYABLE_STATES.contains(state == null ? "" : state) || attempt == attempts - 1) {
                    throw new EvidenceFailure(503, "RETRYABLE_STORAGE_FAILURE");
                }
            }
        }
        throw new EvidenceFailure(503, "RETRYABLE_STORAGE_FAILURE");
    }

    private static String sqlState(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) return sql.getSQLState();
        }
        return null;
    }
}
