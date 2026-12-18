package com.bf.auth.service;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class AuthSqlScope {
    private final JdbcTemplate jdbc;

    public AuthSqlScope(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void registration(String email, String phone) {
        bind(jdbc, "bf.register_email", email);
        bind(jdbc, "bf.register_phone", phone);
    }

    public void adminLogin(String identifier) {
        bind(jdbc, "bf.admin_login", identifier);
    }

    public void ownerLogin(String email) {
        bind(jdbc, "bf.owner_email", email);
    }

    public void subject(UUID actor) {
        bind(jdbc, "bf.auth_subject", actor);
    }

    public void firstStore(UUID tenant) {
        bind(jdbc, "app.tenant_id", tenant);
    }

    public void bankHub(UUID tenant, UUID branch) {
        bind(jdbc, "bf.bank_hub_tenant", tenant);
        bind(jdbc, "bf.bank_hub_branch", branch);
    }

    static void bind(JdbcTemplate jdbc, String name, Object value) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            if ("PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) {
                try (var statement = connection.prepareStatement("select set_config(?, ?, true)")) {
                    statement.setString(1, name);
                    statement.setString(2, value == null ? "" : value.toString());
                    statement.execute();
                }
            }
            return null;
        });
    }
}
