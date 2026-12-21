# Order service — US-08 / US-27 backend / US-19 foundation

## Current Phase 1 financial subset — 21/11/2026

Each committed payment now queues its own Cashflow event in the same transaction
as the payment and idempotency response, including partial payments. The persisted
wire shape is unchanged; occurredAt uses payment.paidAt. Cashflow consumer must
be deployed first. See `cashflow-service/README.md` for replay/reconciliation.

The first COMPLETED payment locks financial mutations (items, discounts/fees,
cancel/discard, merge/split). Additional payments and Kitchen/progress/serving
remain independent. This implements approved D-04/v3.12, not a new tax/fee policy.
Each new payment rechecks the Cashflow shift authority and requires OPEN in the
same tenant/branch; committed replay remains independent of owner availability.
Payment method and integral VND validation use the existing DB money/method domain.
The close-shift/pay race and late settlement policy are not solved by that check.
The detached Mốc A section below records its historical approved scope; the
current legacy runtime fee/discount wiring is not accepted US-30 B. D-02 remains
BLOCKED – Awaiting Business Approval. Existing PAID/table-release defects and
Kitchen/Inventory integration gates remain for their planned phases.

Java 21 / Spring Boot 4 / Spring JDBC / PostgreSQL. US-08 adds production Order
tables and APIs on the scoped US-19 foundation. The foundation fixture remains
test-only. Owner services are not implemented by this change: missing owner
configuration returns 503, and a committed send returns 202 pending durable ACK.

## US-30 milestone A — detached arithmetic

`ManualDiscountCalculator` implements the approved M30-A1..A4 mapping without
wiring into Order, API, persistence or billing. Supply immutable snapshot lines,
explicit size/option eligibility, line adjustments and an optional Order adjustment.
Both discount levels share the eligible components; Order eligibility selects lines.
One adjustment per line and one per Order are representable. Duplicate IDs/targets,
unknown targets and an eligible basis outside 0..original gross are rejected.
Negative option deltas remain included and must satisfy those basis invariants.

Line discounts precede the Order discount on the remaining eligible basis.
BigDecimal HALF_UP rounds VND at each discount target; the Order amount is computed
once and allocated by largest remainder, tied by canonical UUID string ascending.
Requested value/reason, pre-clamp amount, basis, applied amount and clamp flag survive
in the result. A percent above 100 is flagged even on zero basis. This does not
grant approval or bypass limits. An absent adjustment differs from an explicit zero.

Inputs use integral 12-digit size/option amounts, quantity >=1, percent up to 10
integer/2 fractional digits and amount up to 14 integer/2 fractional digits.
Insignificant trailing zeroes are accepted. Calculated money is bounded to 14
integer digits; pre-clamp intermediates may exceed that bound. Failures have a
`PricingCalculationFailure.Code`, with no caller values echoed in the message.
Result lists and input lists are defensively copied. Outputs are sorted by line ID.
The new result precision does not widen the legacy lineDiscount persistence field.

`ServiceFeeCalculator` only multiplies an explicitly labelled post-discount basis
by a supplied percentage, HALF_UP to VND. ENABLED requires basis/rate/policy version;
DISABLED requires explicit policy version and returns zero; UNAVAILABLE returns
an empty Optional amount. Order type never invents a fee policy, including TAKEAWAY.
The result retains its input and rule ID for comparison. It makes no net/gross,
VAT, fee-tax allocation or final-billing decision.

There is no new endpoint, migration, runtime approval stub, audit replacement or
change to Order.totals()/paidSnapshot/VatCalculator. Milestone B needs authoritative
Payment history, versioned tenant/branch/role limit policy, replay-safe approval,
reapproval on content/version changes, audit and a separately approved tax/fee basis.
The calculator cannot authorize an adjustment to a PENDING or PAID Order.
See `bf-product-docs/planning/backend/MAP-ORDER-US30-A-01.md` and
`bf-product-docs/reports/2026-11-16-order-us30-a.md`. Milestone A is not full US-30 Done.

## US-27 takeaway and contact handoff

Create supports explicit `orderType: TAKEAWAY`, `source: POS` and null/absent
`tableId` for CASHIER. The legacy request without orderType remains DINE_IN
and requires tableId. TAKEAWAY never calls Table or allocates a table epoch,
claim or Table outbox event. Financial mutations of TAKEAWAY require CASHIER;
contact permissions are separate. DELIVERY/QR are not implemented.

`order.dependencies.branch.takeaway-policy-url` and a distinct `.secret` must
be provisioned after the Branch owner accepts the proposed contract. There
is no default enabled flag, timezone, cutoff, start or number range. The owner
returns scope, IANA timezone, businessDayStart, queueStart/queueLimit, revision,
validFrom/validUntil and separately published contact policy. Missing or invalid
contact policy does not prevent creating an otherwise valid contact-free order.

The queue is unique per tenant/branch/businessDate, shared across shifts and
devices. The branch-local business day changes at its configured cutoff, not
necessarily at midnight. A number is allocated atomically with DRAFT and replay
result, formatted to at least three digits and retained through retries, new
batches and day/shift changes. Numbers grow beyond 999 without wrapping, up to
the configured limit within VARCHAR(10). Exhaustion or same-day range changes
conflict; discarded committed numbers are never reused. Queue metadata is fixed
in DB and does not replace shiftId for accounting. No reset endpoint exists.

TAKEAWAY Kitchen payload has schemaVersion=2, orderType, queueNo and businessDate.
It requires `order.dependencies.kitchen.receive-takeaway-url`; no v1 fallback.
DINE_IN and persisted legacy outbox payloads remain unchanged. No contact is
included. Read the owner requests before enabling either integration.

`GET/PUT/DELETE /api/v1/orders/{orderId}/contact` stores optional name (120) and
phone (15) separately from the aggregate, item notes, replay results/hashes and
outbox. PUT/DELETE use If-Match and return 204 with ETag, without echoing contact.
They deliberately do not persist request bodies for idempotency. GET is no-store.
CASHIER/MANAGER may view/edit/delete within the authenticated branch; OWNER
may view, and manages collection policy at the Branch owner. WAITER/KITCHEN
are denied before request binding. No CRM record or marketing consent is created.

Collection requires published branch policy with contactRetentionDays in 1..7
and a provisioned cleanup roster. There is no default collection. Editing stops
when the order is fulfilled or cancelled. Completion means all lines SERVED/
CANCELLED, or the Order CANCELLED; PAID alone is not completion. The first
completion fixes contactExpiresAt to completedAt plus policy days times 24 hours.
The domain/save path must be used by future Kitchen completion integration.
Early authorised deletion remains available after completion without changing
financial data. A blank PUT clears contact while the order remains editable.

Configure `ORDER_CONTACT_CLEANUP_AUTHORITIES` as tenant:branch:actor:role entries
allowed by `ORDER_JOB_SCOPES`; it can inherit the configured outbox roster.
The job processes up to 100 expired contacts per branch per poll (default 60s),
locks Orders with SKIP LOCKED and atomically deletes/audits. Repetition is safe.
GET hides expired values immediately; physical deletion latency depends on the
poll/backlog. Audit stores IDs, actor/role, action and timestamp, never values.
No TTL is invented for orders that remain open. Provision and monitor cleanup
capacity before enabling collection.

US-27 adds V2; do not edit V1 or run migrations on an operational DB as a test.
In addition to existing grants, runtime needs SELECT/INSERT/UPDATE on
order_queue_counters, SELECT/INSERT/UPDATE/DELETE on order_contacts and only
SELECT/INSERT on order_contact_audit. All three new tables have FORCE RLS.
Old rows are backfilled DINE_IN without queue numbers; old replay hashes remain
readable. New response nullability/fields need client verification. Migration
compatibility is not a promise of mixed-version rolling safety: drain old Order
readers/writers and coordinate client/Kitchen rollout before enabling TAKEAWAY.

This is Order-only. Branch policy authority, shift/quote contracts, Kitchen v2/
completion callbacks, Payment, Print/labels, Inventory v2 and UI remain owner
integration requirements; passing local tests does not close full US-27.

## US-08 business API

- `POST /api/v1/orders`: DINE_IN draft with `orderId`, `shiftId`, `tableId`,
  `source` (`POS` or `WAITER_TABLET`), and `Idempotency-Key`.
- `GET /api/v1/orders/{orderId}`: scoped detail and strong numeric `ETag`.
- `POST /api/v1/orders/{orderId}/items`, `PUT`/`DELETE .../items/{orderItemId}`:
  draft-only financial changes, `If-Match` and `Idempotency-Key` required.
- `POST .../discard`: controlled DRAFT cancellation and table release.
- `POST .../send-to-kitchen`: selected `orderItemIds`; all unsent quantity of
  each selected draft line is committed. Returns `operationId`, not a Kitchen ACK.
- `GET .../operations/{operationId}`: per-target delivery state, including quarantine.

Repeating a key with the same payload returns the original response before
stale-version checks; a different payload conflicts. Durable bindings have no
automatic expiry. Financial/option edits of sent lines are rejected; calling
for more adds new draft lines. Unique active claims serialize concurrent table
opens. Epochs retained per table fence later occupants. PAID does not release a
table, alter recipes or trigger consumption. Only DRAFT discard is implemented
as a release operation in this handoff.

VAT uses configured product rates, inclusive gross, one HALF_UP/VND rounding
per rate group, then deterministic largest-remainder line allocation. Send
parts and paid locks retain their original snapshots. `totals` means menu
amounts; discounts, service fees, final payment/invoice totals and e-invoice
issuance await owner integration. This code is not a tax compliance certification.
No payment or Kitchen progress endpoint is exposed; the domain hooks cannot be
invoked by WAITER over HTTP.

## Owner integration and outbox

See `bf-product-docs/planning/backend/ORDER-US08-INTEGRATION-REQUESTS.md` for
proposed payloads and unresolved owner responsibilities. No owner URL or
credential is defaulted. Configure action URLs only after owner acceptance:

- `order.dependencies.cashflow.verify-shift-url`
- `order.dependencies.catalog.sales-quote-url`
- `order.dependencies.table.verify-table-url` and `.receive-url`
- `order.dependencies.recipe.reference-set-url`
- `order.dependencies.kitchen.receive-url`

Each owner needs its own `order.dependencies.<owner>.secret` from deployment
secrets. Gateway credentials are rejected. HTTP timeouts are bounded and redirects
disabled. Responses use ApiResponse envelopes; receiving targets must return
`eventId` and `durable=true` after their transaction commits.

The worker is disabled when `ORDER_OUTBOX_AUTHORITIES` is empty. To enable,
provision `ORDER_JOB_SCOPES` as below, and `ORDER_OUTBOX_AUTHORITIES` as comma
separated `tenantUUID:branchUUID:trustedActorUUID:ROLE` entries. These entries
must pass the job roster at startup. Work is claimed per scope with SKIP LOCKED,
a 60-second lease and a fencing token. Delivery runs outside DB transactions
under the stored actor. ACK updates are token-fenced; retry reuses the stored
event/ticket/part payload. Retry uses bounded backoff, then quarantine (default
8 attempts). `ATTENTION_REQUIRED` is visible on operations; no automatic replay
or administrative requeue endpoint is exposed in this release.

No-KDS consumption, KDS callbacks, print jobs, payment and physical table release
after serving remain integration requests. Test doubles are test-only; passing
Order tests does not prove owner E2E, KDS visibility or the P95 target.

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
- US-08 ships `V1__orders_and_committed_send_parts.sql`. Flyway defaults to disabled.
  Applying the reviewed migration requires `ORDER_MIGRATIONS_ENABLED=true` and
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
  The US-08 relay uses this roster; there is no cross-tenant DB discovery.
- Inject `OrderDownstreamHeaders` and supply the specific target credential.
  It refuses the Gateway credential, missing scope and header injection, and
  copies no incoming Authorization/Cookie/role header. Future clients must
  match the target's approved authentication contract.
- Use scoped misses for IDOR (404); log scope/actor/resource/trace without a
  bypass lookup or secrets. Role failures are 403, invalid identity is 401.

## Verification

Ordinary `:order-service:test` runs unit/HTTP foundation, business and adapter tests. The separate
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

US-08 applies Mốc B tests to the seven real Order business tables and the
implemented scoped APIs, including the full HTTP security chain. This does
not complete all US-19: Payment and future endpoints/channels still need their
own isolation coverage. Cache, STOMP, file storage and Text-to-SQL are absent
here; add their isolation gates before use.

## POS sent-line changes (US-22, US-29)

Read the current parts from `GET /api/v1/orders/{orderId}/items/{line}/preparation`.
Submit that exact set as `expected` with the reason, order version and idempotency key
to `POST /api/v1/orders/{orderId}/items/{line}/cancel`. An optional replacement quantity
creates a fresh draft after the Kitchen receipt. Started work requires an independent
approver and PIN plus explicit usage per in-progress part. Poll the operation until
acknowledged. A preparation conflict requires a fresh read and approval.

After Kitchen ACK, Order sends one authenticated `POST /internal/inventory/consumptions/waste`
per started or completed part via `ORDER_DEP_INVENTORY_WASTE_URL`. The body contains
`sourcePartId`, `orderId`, `orderItemId`, `reviewer`, `reason`, `referenceOnly` and
`used` (ingredientId and quantity in stock units). Inventory binds retries to the part
in the tenant and branch. A reference requires an existing SALE for that part and an
empty usage list. A missing SALE keeps delivery pending. Refunds do not reverse stock.

### QA single-stage inventory demonstration

In an isolated demo or test profile set
`order.demo.consumption.<tenant UUID>.<branch UUID>.<prep area UUID>` to
`KDS` or `NO_KDS` for a fixture with one required stage per part. Only use
a fixed recipe catalog in this fixture. No setting enables live cutover.
The send transaction freezes the trigger and part identity. The worker only
claims the check after the original ticket ACK. NO_KDS uses that receipt time
and blocks post-send cancellations pending a stock policy. KDS uses the first
committed non-undo DONE timestamp in the authenticated item-progress response
(`completions` contains partId, ticketId, prepAreaId, quantity and doneAt).
Waiting for preparation does not spend a failure retry. An unavailable Kitchen
does not switch mode. Inventory resolves the recipe at the event time and
deduplicates the sale by sourcePartId. The fixture does not certify a source
epoch, stocktake cutover, routing with multiple required stages or production.

The QA refund worker links selected KDS lines to the original part check.
After its receipt, `POST /internal/inventory/consumptions/refund-waste`
accepts sourcePartId, orderId, orderItemId and refundOperationId from Order
only. It requires a DONE sale in the same branch. It writes a reference
without stock lines or costs. Payment settlement does not wait for it.

In local/demo/test only an OWNER can opt a station into MANUAL or PRINTER. New sends snapshot the mode per part. Non-KDS parts use CHECK_PART after ticket receipt even if no fixture override is set. Confirmation and serving do not deduct again. Refunds do not restore stock automatically. For cancellation, NO_KDS is excluded pending an explicit stock rule.
