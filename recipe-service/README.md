# Recipe service

## PostgreSQL QA for US-18 prerequisites

From the backend root, run `infra/test-inventory-postgres-docker.ps1` with
`-IncludeRecipeChecks`, `-DockerPath`, `-JavaHome` and `-GradleUserHome` pointing
to the installed tools. This runs full Recipe and Inventory test/build tasks
against an isolated PostgreSQL container; no existing database/volume is mounted
and no OpenAPI snapshot is exported. The runner verifies ownership before cleanup.
Docker must be running and the requested image must already exist locally.

`QuantityConcurrentWorkloadTest` is a synthetic four-stream arithmetic workload
at 256 terms / 128 ingredients with 64 historical factors per ingredient. It
checks conservation using independent residual states and shared immutable policies.
Its allocation/heap-pool observations are not SQL concurrency or production sizing.
Passing existing PostgreSQL suites does not verify US-18 binding tables/APIs,
which do not exist yet. See the runtime-readiness report in product docs.

## US-18 A2 reference assembly core

`RecipeReferenceAssembler` captures scoped context, published base/size and
topping recipes, option selection/replacement snapshots, owner-frame provenance,
normalized quantity/waste/conversion/stock unit and ingredient kind. It reuses
the existing stateless option validators and creates a detached immutable object.
Zero base replacements never alter a topping with the same ingredient. Missing
components, conflicting units/kinds, invalid selection or excessive factors fail
the whole capture. No default DISPLAY_ONLY policy is invented for absent history.

`FrozenReferenceSet.resolve` reads only private captured terms; changing source
collections, owner state or publishing a new backdated version cannot alter an
already captured object. It checks tenant/branch/send-part and per-call quantity;
it does not deduplicate consumption or track cumulative quantity. BTP is retained
as a stocked component, never recursively expanded. Future Inventory activation
must decide whether that kind is supported.

`ReferenceCanonicalJson` emits the restricted JCS string/null/boolean/INT profile
after decimal-string normalization and semantic array ordering. It bounds depth,
elements, strings and UTF-8 bytes, rejects unsafe numeric nodes and malformed
surrogates, and hashes the exact canonical bytes with the binding domain prefix.
Golden vectors test UTF-8/digest behavior. This is not a general inbound JSON
schema/duplicate-key parser or a claim of whole-protocol RFC conformance.

**This core does not verify an authority.** OwnerFrame is supplied data, not an
authentication result. Before using capture in a runtime bind endpoint, an owner
adapter must verify coherent revision/evidence, and the recipe loader must obtain
a consistent transaction snapshot. Neither is implemented here. There is no
COMPLETE HTTP response, persistent binding/retry ledger, migration or endpoint.
The same input can be captured repeatedly; runtime idempotency still needs DB.
See `bf-product-docs/reports/2026-11-21-us18-final.md#archive-2026-11-16-order-us18-a2-reference-core`.

## US-18 A2.1 — detached exact-quantity engine

`com.bf.recipe.consumption` implements the approved first independent task of
US-18. It has no Spring bean, HTTP endpoint, SQL repository or runtime writer.
It does not bind recipes, authenticate owner evidence, authorize a quantum
policy, emit a stock event or mark a consumption APPLIED.

- `ExactQuantity`: reduced BigInteger rational; canonical wire parser rejects
  duplicate encodings, unreduced values, signed/nonpositive denominators,
  exponent notation and oversized integers before parsing.
- `NumericDomain`: immutable ingredient/unit/revision plus up to 64 admitted
  unscaled conversion factors; denominator is 1000 × LCM(factors). Extension
  keeps every historical factor. This object is mathematical input, not proof
  of Inventory approval or source certification.
- `ConsumptionQuantityCalculator`: explicit effective quantities AFTER option
  replacement, waste and Recipe conversion; aggregation before one quantum
  rounding per ingredient. It receives policies, prior residuals and balances
  explicitly. No missing policy, residual or balance is assumed zero.
- `QuantityResources` / `QuantityFailure`: N18-V1 limits and structured errors
  without echoing caller values. Stored rational 1024 digits, scratch 2048,
  256 terms / 128 ingredients, metadata 1 KiB. Wire body/depth/collection guards
  belong to a future transport, not this detached engine.

Quantum must be positive and exactly representable in the existing 12,3 stock
ledger. No default follows from a unit label or COUNT/MASS/VOLUME. All factors
must belong to the explicit domain; unit/ingredient mismatch fails. RAW is the
only supported kind here; a BTP term fails the entire calculation without
returning a partial result. Existing BTP/lot/deficit/valuation code is untouched.

For positive exact quantity, x = exact + residualBefore, posted is HALF_UP to
the supplied quantum and residualAfter = x − posted. If exact = 0, posted = 0
and the prior signed residual is preserved (avoids re-rounding a negative half
quantum into a negative post). Zero-post lines remain in the output; this does
not create a journal/revision/movement because persistence is not implemented.
Outputs are immutable and sorted by canonical ingredient UUID. Ledger/balance
overflow rejects the entire computation; source inputs are never clamped.

Tests include a 100,000-call fixed-domain JDK arithmetic workload with canonical
rational conservation and allocation/CPU measurements. The measurements include
the test's verification work and temporary allocations, not live heap sizing,
database storage/latency or business E2E. No production SLA is asserted.

Run from backend root:

```powershell
.\gradlew.bat :recipe-service:test :recipe-service:build --offline --console=plain --rerun-tasks --max-workers=2 --no-parallel
```

US-18 binding/persistence/consumer/checkpoint integration awaits authoritative
Catalog revision evidence, approved per-ingredient quantum policies and an OWNER
alert channel. The user confirmed these are not available. Nothing activates
ingredients or bypasses Inventory-only guards. See the implementation report in
`bf-product-docs/reports/2026-11-21-us18-final.md#archive-2026-11-16-order-us18-a2-numeric` for actual results,
including skipped PostgreSQL checks. US-30 A, money/VAT and Order totals are unchanged.
