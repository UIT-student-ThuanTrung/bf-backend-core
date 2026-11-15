# Order service — US-19 foundation (Mốc A)

Java 21 / Spring Boot 4 / Spring JDBC / PostgreSQL. This milestone has **no
production Order business tables or controllers**. Test handlers/DDL exist
only in `src/test`; they are not included in the application JAR.

## Runtime configuration

Required: `ORDER_DB_URL`, `ORDER_DB_USER`, `ORDER_DB_PASSWORD`,
`INTERNAL_GATEWAY_SECRET`. Supply credentials through deployment secrets,
never source/example files. Use a schema-specific PostgreSQL URL (the JDBC
`currentSchema` option) and a separate runtime login. Port defaults to 8082.

Provision an Order database/schema using an authorized administrative process:

- A distinct migrator/owner controls schema and Flyway history. Runtime is a
  non-owner LOGIN, NOSUPERUSER, NOBYPASSRLS, NOCREATEDB, NOCREATEROLE,
  NOREPLICATION, with no elevated role memberships or schema/database CREATE.
- Grant runtime CONNECT/USAGE and only the SELECT/INSERT/UPDATE/DELETE rights
  needed on approved domain tables. No TRUNCATE/TRIGGER/DDL, ownership, or
  mutation of Flyway history. Do not grant blanket rights on every new table.
- Domain migrations must add tenant/branch NOT NULL, ENABLE + FORCE RLS,
  USING + WITH CHECK, tenant-leading indexes and scoped parent/child FKs.
  Global/system tables need an explicitly reviewed exception.
- No production migration is shipped in Mốc A. Flyway defaults to disabled.
  Future approved migrations require `ORDER_MIGRATIONS_ENABLED=true` and
  explicit `ORDER_MIGRATION_DB_URL`, `ORDER_MIGRATION_DB_USER`,
  `ORDER_MIGRATION_DB_PASSWORD`; reusing runtime credentials is rejected.

Startup checks the actual login, its privileges/ownership and tenant-table
structure. The same runtime role guard runs on tenant transactions. These
checks do not replace behavioural RLS tests or authenticate a compromised DB
credential.

## Boundaries for future Order work

- Gateway authenticates JWT. Order validates the mandatory internal credential
  and canonical tenant/branch/user UUIDs plus role. No direct JWT fallback.
  Internal paths remain closed until a caller-specific contract is approved.
- `CommonAutoConfiguration` is excluded locally. Shared `ApiResponse` and
  `TenantContextHolder` are reused, without duplicate header/security filters.
- Enter trusted identity with `OrderScopeContext.call`, use
  `OrderTransactionExecutor.read/write/requiresNew` for tenant SQL. Scope
  settings are transaction-local on the same JDBC connection; repositories
  still require explicit scope predicates. Never use session-level tenant SET.
- All reads, lists, aggregates, native SQL and exports follow the same boundary.
  Changing tenant/branch inside a transaction is rejected. REQUIRES_NEW uses
  the same scope and a fresh connection; size pools for that use before enabling it.
- `OrderJobExecutor` accepts only scopes provisioned in `ORDER_JOB_SCOPES`, a
  comma-separated list of canonical `tenantUUID:branchUUID` pairs. Empty means
  no jobs. Supply actors from trusted stored authority, not browser payloads.
  There is no scheduler, outbox relay or cross-tenant DB discovery in Mốc A.
- Inject `OrderDownstreamHeaders` and supply the specific target credential.
  It refuses the Gateway credential, missing scope and header injection, and
  copies no incoming Authorization/Cookie/role header. Future clients must
  match the target's approved authentication contract.
- Use scoped misses for IDOR (404); log scope/actor/resource/trace without a
  bypass lookup or secrets. Role failures are 403, invalid identity is 401.

## Verification

Ordinary `:order-service:test` runs unit/HTTP foundation tests. The separate
`:order-service:tenantIsolationTest` always runs against the current QA DB,
never uses cached/up-to-date evidence, fails if configuration is absent and
fails for zero discovered tests or any skips. It does not run as part of a
plain `test`/`build`; CI explicitly requires it in addition to unit tests/build.

Windows, from the repository root:

```powershell
.\infra\test-order-postgres-docker.ps1 -DockerPath '<installed Docker CLI>' -JavaHome '<JDK 21>' -GradleUserHome '<Gradle cache>'
# Also run every backend module's normal test/build:
.\infra\test-order-postgres-docker.ps1 -DockerPath '<installed Docker CLI>' -JavaHome '<JDK 21>' -GradleUserHome '<Gradle cache>' -AllBackendChecks
```

Linux/CI: `bash infra/test-order-postgres-docker.sh`.

Both create their own loopback-only `order_us19_test` database/container with
an ephemeral password file and remove only their resources. The suite creates
a random fixture schema and a real non-owner runtime LOGIN (not SET ROLE from
an admin connection). No existing data volume or business DB is mounted.

For an existing explicitly isolated QA DB, supply `ORDER_TEST_JDBC_URL`,
`ORDER_TEST_DB_USER`, `ORDER_TEST_DB_PASSWORD`. The URL must be exactly a
loopback PostgreSQL URL with explicit port and database `order_us19_test`.
The test admin must be able to create/drop its random schemas and runtime
roles. Never point these settings at an operational database.

CI activates the PostgreSQL job for Order/common/root/Gateway/infra changes
and uploads XML/reports even on failure. Branch protection must require this
job in repository settings; this change does not modify those remote settings.

## Remaining milestone

US-19 is not complete for Order business endpoints. Mốc B must apply and test
the foundation on real Order/Item/Option/Payment/outbox tables and every real
endpoint as those approved capabilities are implemented. Cache, STOMP, file
storage and Text-to-SQL are absent here; add their isolation gates before use.
