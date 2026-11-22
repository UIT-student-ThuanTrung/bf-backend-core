# Catalog service

## US18 Catalog evidence (phase Catalog only)

Additive Flyway V4 supplies immutable scoped capture/claim receipts and a request
ledger. Runtime requires SELECT/INSERT on the four `catalog_*` evidence tables
and UPDATE only on `catalog_evidence_requests`; no evidence/claim UPDATE/DELETE,
TRUNCATE or schema-owner/BYPASSRLS rights. FORCE RLS uses transaction-local
`bf.evidence_tenant` + `bf.evidence_branch`. Live graph tables require SELECT;
legacy global-ID joins are tenant-checked, including corrupted cross-tenant links.
Claim locks its parent request, avoiding an UPDATE grant on immutable evidence.

Internal endpoints, excluded from Gateway:

- POST `/internal/catalog/v1/recipe-owner-evidence`
- GET `/internal/catalog/v1/recipe-owner-evidence/{evidenceId}`
- POST `/internal/catalog/v1/recipe-owner-evidence/{evidenceId}/binding-claims`
- GET `/internal/catalog/v1/recipe-owner-evidence/{evidenceId}/binding-claims/{claimRequestId}`

Headers: dedicated `X-Internal-Secret`, `X-Tenant-Id`, `X-Branch-Id`. Scope headers
select an already granted pair; they do not grant access. OWNER/Gateway identity
cannot substitute for the Recipe credential. Claim requires strong If-Match.
GET conditional responses authorize scope before comparing ETag.

External deployment configuration (no default secret, window or production seed):

- `catalog.evidence.grants[n]`: credential-id, principal-id, secret (from secret
  store), revision, enabled, actions, allowed-scopes[n].tenant-id/branch-id.
  Actions: RECIPE_CATALOG_CAPTURE, RECIPE_CATALOG_CLAIM, RECIPE_CATALOG_READ or
  RECONCILE_READ. Distinct credentials may share a stable principal for rotation;
  disable the old grant to revoke it. Registry changes require deployment/audit.
- `catalog.evidence.admissions[n]`: tenant-id, branch-id, revision,
  approval-reference, effective-from, admission-window (exact positive Duration
  compatible with microsecond PostgreSQL precision), approved. Exactly one valid
  entry for a scope. Missing/unapproved configuration fails capture with503.
- `catalog.evidence.storage-attempts`: optional positive total attempts per local
  storage phase for serialization/deadlock/unique races only. Absent means initial
  attempt only; no automatic retries. No background transport retry worker.

Configure TLS/secret provisioning/runtime DB grants through deployment controls.
Do not put credentials or approval/window values from QA fixtures into production.
API metadata is Catalog1.1.0; request OpenAPI DTOs describe strict JSON shapes.
The complete candidate/approved-subset contract and JSON Schema live in the docs
repo under `planning/backend/CONTRACT-CATALOG-US18-EVIDENCE-01.md`.

Capture reads product/variant/options/rules in one REPEATABLE READ transaction.
It freezes references, not Order send permission or an atomic cross-service sale.
Admission expiry gates only first claim; same committed claim retries return old
receipt after expiry. Capture/claim ACK follows database commit. Expired/orphan
receipts are retained; no cleanup/release/renew/revocation lease or background
cross-service reconciler. Audit stores authenticated principal/credential revision
for HTTP operations; direct service-level QA calls have no transport principal.
No request/secret payload logging in the evidence code.

Recovery: repeat POST with the same IDs/content to obtain a lost receipt, or GET
known receipt ID. Pending captures survive transient failure; rejected capture
business requests retain their outcome. Never interpret timeout/404 as Order cancellation.

QA (disposable database, actual non-owner login and HTTP/TCP):

```powershell
./infra/test-catalog-postgres-docker.ps1 -DockerPath <docker.exe> -JavaHome <jdk21> -GradleUserHome <gradle-cache>
```

No Recipe binding/runtime policy assignment, Inventory consumer, SALE producer,
external stocktake certification, email delivery or full I1/I2 acceptance here.
