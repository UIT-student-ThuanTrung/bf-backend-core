package com.bf.order.persistence;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Structural tripwire; behavioural cross-tenant tests remain mandatory for every real table/API. */
@Component
public class OrderSchemaGuard {
    private final JdbcTemplate jdbc;
    public OrderSchemaGuard(JdbcTemplate jdbc) { this.jdbc=jdbc; }

    public void verify() {
        Integer unsafe=jdbc.queryForObject("""
            select count(*) from pg_class c join pg_namespace n on n.oid=c.relnamespace
            where n.nspname=current_schema() and c.relkind in ('r','p')
              and exists(select 1 from pg_attribute a where a.attrelid=c.oid and a.attname='tenant_id' and not a.attisdropped)
              and (not c.relrowsecurity or not c.relforcerowsecurity
                or not exists(select 1 from pg_attribute a where a.attrelid=c.oid and a.attname='tenant_id' and a.attnotnull and not a.attisdropped)
                or not exists(select 1 from pg_attribute a where a.attrelid=c.oid and a.attname='branch_id' and a.attnotnull and not a.attisdropped)
                or not exists(select 1 from pg_policy p where p.polrelid=c.oid and p.polqual is not null and p.polwithcheck is not null)
                or not exists(select 1 from pg_index i join pg_attribute a on a.attrelid=c.oid and a.attname='tenant_id'
                    where i.indrelid=c.oid and i.indisvalid and i.indkey[0]=a.attnum))
            """,Integer.class);
        if(unsafe==null || unsafe!=0)throw new IllegalStateException("Order tenant tables require branch scope, FORCE RLS, read/write policy and tenant-leading index");
    }
}
