package com.bf.order.persistence;

import com.bf.order.context.OrderScopeContext;
import com.bf.order.security.TenantBranchScope;
import java.util.Objects;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** All tenant reads and writes use a transaction-local scope on the actual JDBC connection. */
@Component
public class OrderTransactionExecutor {
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager manager;
    private final OrderDatabaseRoleGuard roles;

    public OrderTransactionExecutor(JdbcTemplate jdbc, PlatformTransactionManager manager, OrderDatabaseRoleGuard roles) {
        this.jdbc = jdbc;
        this.manager = manager;
        this.roles = roles;
    }

    public <T> T read(Function<JdbcOperations, T> operation) { return execute(operation, true, false); }
    public <T> T write(Function<JdbcOperations, T> operation) { return execute(operation, false, false); }
    public <T> T requiresNew(Function<JdbcOperations, T> operation) { return execute(operation, false, true); }

    private <T> T execute(Function<JdbcOperations, T> operation, boolean readOnly, boolean requiresNew) {
        Objects.requireNonNull(operation);
        TenantBranchScope scope = OrderScopeContext.requireTenantBranch();
        // Check the suspended transaction too, before acquiring a REQUIRES_NEW connection.
        if (TransactionSynchronizationManager.isActualTransactionActive()) validateBoundScope(scope);
        var transaction = new TransactionTemplate(manager);
        transaction.setReadOnly(readOnly);
        if (requiresNew) transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return transaction.execute(status -> {
            validateBoundScope(scope);
            roles.verify(); // Same transaction-bound connection; reject unsafe accounts before tenant SQL.
            jdbc.queryForObject("select set_config('app.tenant_id', ?, true)", String.class, scope.tenantId().toString());
            jdbc.queryForObject("select set_config('app.branch_id', ?, true)", String.class, scope.branchId().toString());
            return operation.apply(jdbc);
        });
    }

    private void validateBoundScope(TenantBranchScope expected) {
        jdbc.query("select nullif(current_setting('app.tenant_id',true),''), nullif(current_setting('app.branch_id',true),'')", rows -> {
            String tenant = rows.getString(1), branch = rows.getString(2);
            if ((tenant != null && !tenant.equals(expected.tenantId().toString()))
                    || (branch != null && !branch.equals(expected.branchId().toString()))) {
                throw new IllegalStateException("Cannot change transaction tenant or branch");
            }
        });
    }
}
