package com.bf.recipe;

import com.bf.common.multitenancy.TenantContextHolder;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;

@Component
public class RecipeTenantTransaction implements TransactionExecutionListener {

    private final JdbcTemplate jdbc;

    public RecipeTenantTransaction(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void afterBegin(TransactionExecution transaction, Throwable failure) {
        if (failure != null || !transaction.isNewTransaction()) {
            return;
        }
        var tenant = TenantContextHolder.getTenantId();
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            if ("PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) {
                try (var statement = connection.prepareStatement("select set_config('app.tenant_id', ?, true)")) {
                    statement.setString(1, tenant == null ? "" : tenant.toString());
                    statement.execute();
                }
            }
            return null;
        });
    }
}
