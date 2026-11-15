package com.bf.order.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** This application's runtime account must never also be its schema migrator. */
@Component
public class OrderDatabaseRoleGuard {
    private final JdbcTemplate jdbc;

    public OrderDatabaseRoleGuard(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void verify() {
        jdbc.execute((ConnectionCallback<Void>) connection -> { verify(connection); return null; });
    }

    public void verify(Connection connection) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
            select current_user = session_user
                and not (r.rolsuper or r.rolbypassrls or r.rolcreaterole or r.rolcreatedb or r.rolreplication)
                and not has_database_privilege(current_user, current_database(), 'CREATE')
                and not has_schema_privilege(current_user, current_schema(), 'CREATE')
                and not exists (select 1 from pg_roles other
                    where other.oid <> r.oid and pg_has_role(current_user, other.oid, 'MEMBER'))
                and not exists (select 1 from pg_class c join pg_namespace n on n.oid=c.relnamespace
                    where n.nspname=current_schema() and (c.relowner=r.oid or
                        (c.relkind in ('r','p') and (has_table_privilege(current_user,c.oid,'TRUNCATE')
                            or has_table_privilege(current_user,c.oid,'TRIGGER'))))) as permitted
            from pg_roles r where r.rolname=current_user
            """)) {
            if (!rows.next() || !rows.getBoolean(1)) {
                throw new IllegalStateException("Order requires a non-owner runtime login without elevated membership, DDL or RLS bypass");
            }
        }
    }
}
