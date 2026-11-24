package com.bf.catalog.evidence;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Driver doubles verify retry classification; PostgreSQL tests certify actual transactions. */
class EvidenceTransactionsTest {
    private static final EvidenceSettings.Scope SCOPE = new EvidenceSettings.Scope(UUID.randomUUID(), UUID.randomUUID());
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DataSource source = mock(DataSource.class);
    private final List<Connection> connections = new ArrayList<>();

    private EvidenceTransactions transactions(Integer attempts) throws SQLException {
        when(jdbc.getDataSource()).thenReturn(source);
        doAnswer(invocation -> {
            Connection connection = mock(Connection.class);
            when(connection.getAutoCommit()).thenReturn(true);
            when(connection.getTransactionIsolation()).thenReturn(Connection.TRANSACTION_READ_COMMITTED);
            connections.add(connection);
            return connection;
        }).when(source).getConnection();
        return new EvidenceTransactions(jdbc, new EvidenceSettings(null, null, attempts));
    }

    private DataAccessResourceFailureException failure(String state) {
        return new DataAccessResourceFailureException("QA injected", new IllegalStateException(new SQLException("QA", state)));
    }

    @Test void absentBudgetMakesExactlyOneAttempt() throws Exception {
        var transactions = transactions(null);
        var count = new AtomicInteger();
        assertThatThrownBy(() -> transactions.readCommitted(SCOPE, () -> {
            count.incrementAndGet();
            throw failure("40001");
        })).isInstanceOfSatisfying(EvidenceFailure.class, error -> {
            assertThat(error.status).isEqualTo(503);
            assertThat(error.code).isEqualTo("RETRYABLE_STORAGE_FAILURE");
        });
        assertThat(count.get()).isEqualTo(1);
        verify(connections.getFirst()).rollback();
        verify(connections.getFirst()).close();
    }

    @Test void invalidBudgetFailsBeforeOpeningTransaction() throws Exception {
        for (int budget : List.of(0, -1)) {
            assertThatThrownBy(() -> transactions(budget).readCommitted(SCOPE, () -> "unexpected"))
                    .isInstanceOfSatisfying(EvidenceFailure.class, error -> assertThat(error.status).isEqualTo(503));
        }
        verify(source, never()).getConnection();
    }

    @Test void eachRetryableSqlStateRetriesEntireCallbackOnNewTransaction() throws Exception {
        for (String state : List.of("40001", "40P01", "23505")) {
            connections.clear();
            var transactions = transactions(3);
            var count = new AtomicInteger();
            assertThat(transactions.repeatableRead(SCOPE, () -> {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
                assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isFalse();
                if (count.incrementAndGet() < 3) throw failure(state);
                return "committed";
            })).isEqualTo("committed");
            assertThat(count.get()).isEqualTo(3);
            assertThat(connections).hasSize(3).doesNotHaveDuplicates();
            for (int index = 0; index < 3; index++) {
                verify(connections.get(index)).setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                verify(connections.get(index)).close();
                if (index < 2) verify(connections.get(index)).rollback();
                else verify(connections.get(index)).commit();
            }
        }
    }

    @Test void configuredBudgetExhaustsWithoutExtraAttempt() throws Exception {
        var transactions = transactions(2);
        var count = new AtomicInteger();
        assertThatThrownBy(() -> transactions.readCommitted(SCOPE, () -> {
            count.incrementAndGet();
            throw failure("23505");
        })).isInstanceOfSatisfying(EvidenceFailure.class, error -> assertThat(error.code).isEqualTo("RETRYABLE_STORAGE_FAILURE"));
        assertThat(count.get()).isEqualTo(2);
        assertThat(connections).hasSize(2);
    }

    @Test void nonretryableOrMissingSqlStateDoesNotRetry() throws Exception {
        for (String state : new String[]{"23514", null}) {
            connections.clear();
            var transactions = transactions(4);
            assertThatThrownBy(() -> transactions.readCommitted(SCOPE, () -> { throw failure(state); }))
                    .isInstanceOfSatisfying(EvidenceFailure.class, error -> assertThat(error.status).isEqualTo(503));
            assertThat(connections).hasSize(1);
        }
        connections.clear();
        var transactions = transactions(4);
        assertThatThrownBy(() -> transactions.readCommitted(SCOPE, () -> {
            throw new DataAccessResourceFailureException("QA no SQL cause");
        })).isInstanceOf(EvidenceFailure.class);
        assertThat(connections).hasSize(1);
    }

    @Test void businessAndChecksumFailuresAreUnchangedAndNeverRetried() throws Exception {
        var transactions = transactions(4);
        var business = new EvidenceFailure(409, "QA_BUSINESS");
        assertThatThrownBy(() -> transactions.readCommitted(SCOPE, () -> { throw business; })).isSameAs(business);
        var checksum = new IllegalStateException("Stored evidence digest mismatch");
        assertThatThrownBy(() -> transactions.readCommitted(SCOPE, () -> { throw checksum; })).isSameAs(checksum);
        assertThat(connections).hasSize(2);
    }

    @Test void scopeIsEstablishedBeforeCallbackAndThreadResourcesAreReleased() throws Exception {
        var transactions = transactions(1);
        assertThat(transactions.readCommitted(SCOPE, () -> {
            verify(jdbc).queryForObject(eq("select set_config('bf.evidence_tenant',?,true)"), eq(String.class), eq(SCOPE.tenantId().toString()));
            verify(jdbc).queryForObject(eq("select set_config('bf.evidence_branch',?,true)"), eq(String.class), eq(SCOPE.branchId().toString()));
            assertThat(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()).isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
            return "ok";
        })).isEqualTo("ok");
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(TransactionSynchronizationManager.hasResource(source)).isFalse();
        verify(connections.getFirst(), never()).setReadOnly(true);
    }
}
