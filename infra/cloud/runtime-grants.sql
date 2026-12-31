\connect auth_db
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO auth_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO auth_runtime;
REVOKE ALL ON TABLE flyway_schema_history FROM auth_runtime;
REVOKE ALL ON auth_mfa_bootstrap_authorizations FROM auth_runtime;
GRANT SELECT, UPDATE(consumed_at) ON auth_mfa_bootstrap_authorizations TO auth_runtime;
REVOKE UPDATE, DELETE ON auth_access_revocation_events FROM auth_runtime;
\connect catalog_db
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO catalog_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO catalog_runtime;
REVOKE ALL ON TABLE flyway_schema_history FROM catalog_runtime;
\connect recipe_db
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO recipe_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO recipe_runtime;
REVOKE ALL ON TABLE flyway_schema_history FROM recipe_runtime;
\connect table_db
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO table_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO table_runtime;
REVOKE ALL ON TABLE flyway_schema_history FROM table_runtime;
\connect order_db
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO order_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO order_runtime;
REVOKE ALL ON TABLE flyway_schema_history FROM order_runtime;
\connect kitchen_db
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO kitchen_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO kitchen_runtime;
REVOKE ALL ON TABLE flyway_schema_history FROM kitchen_runtime;
\connect inventory_db
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO inventory_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO inventory_runtime;
REVOKE ALL ON TABLE flyway_schema_history FROM inventory_runtime;
\connect cashflow_db
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO cashflow_runtime;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO cashflow_runtime;
REVOKE ALL ON TABLE flyway_schema_history FROM cashflow_runtime;
