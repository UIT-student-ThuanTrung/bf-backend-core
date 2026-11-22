# Inventory service

## US-18 P1 quantity policy management

V10 adds explicit RAW/current-stock-unit policy proposals and immutable approved
definitions. POST/GET `/api/v1/inventory/consumption-policies`, POST `/{id}/submissions`
and `/{id}/approvals` support scoped identities, ETags and persisted idempotency.
OWNER/MANAGER may propose; only OWNER approves. An OWNER may approve their own
first policy only if no committed stock movement exists anywhere in the tenant
for that ingredient and no policy was previously approved. Otherwise an independent
OWNER is required. Delegated MANAGER approval is not implemented.

A tenant-only sticky history marker is backfilled from real movements and updated
in the movement transaction. Approval and the movement trigger acquire the same
ingredient row lock, including movements from another branch hidden by branch RLS.
The marker stores no quantities or PII; no policy data is seeded. Migration locking
and all existing writers need the PostgreSQL regression before deployment.

Quantum is explicit canonical rational, positive and exactly representable by
DECIMAL(12,3); the only rounding mode is HALF_UP. WHOLE requires an integral
quantum. Checking recipe exact quantities against WHOLE is still a binding/consumer
integration task: this management API never resolves or posts an effect. Approval
does not assign/activate a policy, change stock/residuals, certify a source or enable
SALE/external stocktake. There are no activation/assignment/transition endpoints.
See the approved product-docs addendum3.9 and P1 report for actual QA evidence.

## Combined PostgreSQL regression

The existing `infra/test-inventory-postgres-docker.ps1` runner accepts
`-IncludeRecipeChecks` for unfiltered Recipe and Inventory test/build tasks in a
disposable PostgreSQL database. It cannot be combined with `-TestFilter` or
`-AllBackendChecks`. No existing database/volume is mounted; contracts are not
exported. Existing Inventory tests connect directly using an ephemeral non-owner,
NOSUPERUSER/NOBYPASSRLS login. They verify session_user/current_user, schema
ownership and RESET ROLE without recovering administrator privileges.
This proves only the covered legacy schemas/writers,
not US-18 inbox/journal/residual/registry SQL, which has not been implemented.

## US-18 A4 checkpoint/lifecycle core

`ConsumptionCheckpointPlanner` freezes a trusted registry/barrier vector and
validates scope, epoch, request, receipt identities and all registered streams.
A barrier below already applied slots is a protocol violation; the cut does
not chase a later watermark. Empty registry is not Inventory-only certification.

`planSnapshot` requires unchanged roster/invalidation, matching fence owner/
token/generation with a current live lease, and contiguous prefixes exactly at
the frozen cut. It carries local movement revision and effect revision separately.
The result is an intent, not a committed READY receipt, quantity/residual/policy
snapshot or proof of physical reconciliation. A gap never becomes READY here.

Watchdog ignores another owner/token/generation and respects a renewed lease;
only its own expired lease produces invalidate/release intent. Actual DB release
still requires token/expiry CAS. Late-case intents distinguish review invalidation
before approval and blocking the next stocktake after approval; no quantity/cost
or timestamp is changed.

`ConsumptionSourceLifecycle` plans drain/fence/retire without changing a registry.
Drain seals a terminal barrier; retirement requires that complete prefix and no
unresolved cases. No method activates a source. An emergency fence without a
terminal seal cannot retire automatically. Evidence strings are provenance, not
authentication or cutover certification.

There is no Order cursor/barrier endpoint, SQL coordinator/receipt/fence, watchdog
worker, Stocktake integration, provisioning or cutover rehearsal in these helpers.
I1/I2 remain unmet; existing migrations/guards/contracts are unchanged. See
`bf-product-docs/reports/2026-11-21-us18-final.md#archive-2026-11-16-order-us18-a4-core` for actual verification.

## US-18 A3 detached core

`com.bf.inventory.consumption` prepares decisions and write intents. No class in
this package is a Spring service, controller, repository or worker. The existing
legacy consumption endpoint, security, migrations and Inventory-only guard are
unchanged. There is no v2 API, live registry, policy provisioning or stock writer.

`ConsumptionReceiveGuard` checks a typed event identity view against supplied
authentication/registry/receipt snapshots. It distinguishes next slot, waiting
gap, receive fence, late-case quarantine and return of an existing receipt.
Matching recorded duplicates are checked after scope/principal/epoch but before
mutable activation/fence rules. Event/part/slot mismatches fail rather than
overwriting data. KDS DONE and no-KDS SENT_WITHOUT_KDS have different shapes.
It does not verify credentials, compute a fingerprint, prove trigger evidence,
advance a prefix, persist quarantine or enforce uniqueness under concurrency.
Inputs must eventually be loaded by a trusted service under transaction locks.

`ConsumptionEffectPlanner` validates reference/binding and per-ingredient policy
manifest identities, full vector coverage, explicit quantum/domain factors and
prior residual/unit/policy/domain provenance. It returns immutable journal and
movement intents tied to the original event/effect/stream/hash. A different
prior revision/unit is rejected; policy conversion needs a separate audited
workflow, not an implicit residual reset. Missing prior state is never zero.

Quantity uses canonical numerator/denominator strings and bounded BigInteger
common-denominator arithmetic. Rounding is HALF_UP to the explicit representable
quantum; exact zero preserves the signed residual. Every component has a journal
intent, including posted=0. Only positive posted quantities create negative SALE
movement intents. `nextEffectRevision` is an intent, not a committed revision;
V8 local movement revision is untouched. Overflow rejects the entire plan.
Null unit cost remains pending; explicit zero cost is retained. RAW-only plans
reject any BTP component without expanding it or posting only the RAW subset.

`Resolved`/`Manifest`/`Registration` are internal input models, not a released
wire contract or proof of authority. The future Recipe adapter must verify the
binding and provenance including conversion factors; denominator divisibility
alone does not establish factor admission. A2 currently has only detached core,
so I1 is still unmet. There is no fallback to current Recipe preview.

Run tests/build from backend root:

```powershell
.\gradlew.bat :inventory-service:test :inventory-service:build --offline --console=plain --rerun-tasks --max-workers=2 --no-parallel
```

See `bf-product-docs/reports/2026-11-21-us18-final.md#archive-2026-11-16-order-us18-a3-core` for actual counts,
PostgreSQL skips and remaining work. Unit decisions/plans are not proof of atomic
SQL effects, durable deduplication, APPLIED, replay/alert delivery or E2E. No
producer/source activation or Inventory-only guard bypass is implemented.
