-- V11 binds its SQL references at definition time. Runtime roles receive
-- EXECUTE explicitly during provisioning, never membership in these roles.
CREATE FUNCTION catalog_due_tenants() RETURNS SETOF uuid
LANGUAGE sql STABLE SECURITY INVOKER
BEGIN ATOMIC
    SELECT DISTINCT tenant_id FROM product_branch_settings
    WHERE NOT is_available AND available_again_at < CURRENT_TIMESTAMP;
END;

REVOKE ALL ON FUNCTION catalog_owner_graph_valid(uuid), catalog_due_tenants() FROM PUBLIC;
DO $scope$
DECLARE
    ns text := current_schema();
    suffix text := md5(current_database() || ':' || ns);
    graph_role text := 'bf_graph_' || suffix;
    due_role text := 'bf_due_' || suffix;
    rel text;
    cols text;
BEGIN
    EXECUTE format('CREATE ROLE %I NOLOGIN NOSUPERUSER NOBYPASSRLS NOINHERIT', graph_role);
    EXECUTE format('CREATE ROLE %I NOLOGIN NOSUPERUSER NOBYPASSRLS NOINHERIT', due_role);
    EXECUTE format('GRANT USAGE, CREATE ON SCHEMA %I TO %I, %I', ns, graph_role, due_role);
    EXECUTE format('ALTER FUNCTION catalog_owner_graph_valid(uuid) OWNER TO %I', graph_role);
    EXECUTE format('ALTER FUNCTION catalog_due_tenants() OWNER TO %I', due_role);
    EXECUTE format('REVOKE CREATE ON SCHEMA %I FROM %I, %I', ns, graph_role, due_role);
    FOREACH rel IN ARRAY ARRAY['products','categories','product_variants','option_groups',
                                'option_items','product_option_groups','product_branch_settings','product_availability_logs']
    LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', rel);
        EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', rel);
        EXECUTE format($sql$CREATE POLICY catalog_scope ON %I USING
            (tenant_id = COALESCE(NULLIF(current_setting('bf.evidence_tenant',true),''),
                                  NULLIF(current_setting('app.tenant_id',true),''))::uuid)
            WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id',true),'')::uuid)$sql$, rel);
        cols := CASE rel
            WHEN 'products' THEN 'id,tenant_id'
            WHEN 'product_variants' THEN 'id,tenant_id,product_id'
            WHEN 'option_groups' THEN 'id,tenant_id'
            WHEN 'product_option_groups' THEN 'tenant_id,product_id,option_group_id'
            WHEN 'option_items' THEN 'tenant_id,option_group_id'
        END;
        IF cols IS NOT NULL THEN
            EXECUTE format('GRANT SELECT (%s) ON %I TO %I', cols, rel, graph_role);
            EXECUTE format('CREATE POLICY graph_keys ON %I FOR SELECT TO %I USING (true)', rel, graph_role);
        END IF;
    END LOOP;
    EXECUTE format('GRANT SELECT (tenant_id,is_available,available_again_at) ON product_branch_settings TO %I', due_role);
    EXECUTE format('CREATE POLICY due_rows ON product_branch_settings FOR SELECT TO %I
        USING (NOT is_available AND available_again_at < CURRENT_TIMESTAMP)', due_role);
END;
$scope$;
ALTER FUNCTION catalog_owner_graph_valid(uuid) SET search_path = pg_catalog, pg_temp;
ALTER FUNCTION catalog_due_tenants() SET search_path = pg_catalog, pg_temp;
ALTER FUNCTION catalog_owner_graph_valid(uuid) SECURITY DEFINER;
ALTER FUNCTION catalog_due_tenants() SECURITY DEFINER;

-- One invoker statement after the quote snapshot. Function-local settings
-- are restored on return, including when the caller reuses a connection.
CREATE FUNCTION catalog_quote_setting(scope uuid, branch uuid, product uuid)
RETURNS SETOF product_branch_settings LANGUAGE sql VOLATILE SECURITY INVOKER
SET app.tenant_id = ''
BEGIN ATOMIC
    SELECT set_config('app.tenant_id', scope::text, true);
    SELECT s.* FROM product_branch_settings s
    WHERE s.tenant_id = scope AND s.branch_id = branch AND s.product_id = product;
END;
REVOKE ALL ON FUNCTION catalog_quote_setting(uuid,uuid,uuid) FROM PUBLIC;
