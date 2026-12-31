package com.bf.auth.service;

import com.bf.auth.exception.RevocationOperationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScopedRevocationReadTest {
    private final Connection connection = mock(Connection.class);
    private final PreparedStatement statement = mock(PreparedStatement.class);
    private final ResultSet scope = mock(ResultSet.class);
    private final ResultSet bindings = mock(ResultSet.class);
    private AccessRevocationStore store;

    @BeforeEach
    void prepare() throws SQLException {
        DataSource source = mock(DataSource.class);
        when(source.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.getConnection()).thenReturn(connection);
        when(statement.execute()).thenReturn(true);
        when(statement.getResultSet()).thenReturn(scope, bindings);
        when(scope.next()).thenReturn(true, false);
        when(statement.getMoreResults()).thenReturn(true);
        store = new AccessRevocationStore(new JdbcTemplate(source));
    }

    private void verifyBinding() {
        store.verifyPosBinding("test-key", UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
    }

    private void expectUnavailable() {
        assertThatThrownBy(this::verifyBinding)
                .isInstanceOfSatisfying(RevocationOperationException.class,
                        error -> assertThat(error.status()).isEqualTo(503));
    }

    @Test
    void emptyBindingRequiresBothResultsInOneExecution() throws SQLException {
        verifyBinding();
        verify(statement).execute();
        verify(statement).getMoreResults();
        verify(scope).close();
        verify(bindings).next();
        verify(bindings).close();
    }

    @Test
    void missingSecondResultIsNotAnUnboundDevice() throws SQLException {
        when(statement.getMoreResults()).thenReturn(false);
        expectUnavailable();
    }

    @Test
    void invalidScopeCardinalityFailsBeforeReadingBindings() throws SQLException {
        when(scope.next()).thenReturn(true, true);
        expectUnavailable();
        verify(statement, never()).getMoreResults();
    }

    @Test
    void transactionLocalScopeCannotRunInAutoCommit() throws SQLException {
        when(connection.getAutoCommit()).thenReturn(true);
        expectUnavailable();
        verify(statement, never()).execute();
    }
}
