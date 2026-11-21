# Cashflow — Order income, Phase 1 T01

`POST /internal/cashflow/receive` records each committed Order payment, including
partial settlements. The existing wire record name `OrderPaidPayload` is retained
for compatibility; it does not mean that only a PAID Order can deliver income.
The trusted producer always supplies paymentId and the original payment paidAt.
Order sends the Cashflow-specific credential and tenant/branch scope, without
X-User-Id/X-User-Role Gateway identity headers. The latter activate the shared
Gateway authentication filter and are not part of Cashflow service ingress.

Event and payment identities are serialized with transaction advisory locks.
The original inbox stores the complete business content. Exact retries and new
event aliases with identical content acknowledge the incoming event without
adding cashbook money. Changed amount, payment method, order, shift, scope or
occurredAt conflicts. Inbox and immutable cashbook posting commit atomically;
the controller returns durable ACK only after the service transaction returns.
Legacy single-payment payloads without paymentId continue to use orderId as
source identity. Old inbox source_id=orderId rows remain readable through the
originating cashbook event; no historical data rewrite or migration is needed.

Deploy the compatible Cashflow consumer before enabling the changed Order
producer. Do not rewrite previously committed outbox payloads or cashbook rows.
Do not automatically backfill missing historical payments with invented events.

## Verification

From the backend root, run ordinary `:cashflow-service:test :cashflow-service:build`
and the mandatory `:cashflow-service:orderPaymentPostgresTest` task. The latter
requires CASHFLOW_TEST_JDBC_URL to name a loopback, explicit-port, disposable
`cashflow_order_test` database plus CASHFLOW_TEST_DB_USER/PASSWORD. It refuses
zero tests/skips and is never satisfied by cached results. Ordinary test/build
does not run the dedicated financial PostgreSQL suites.

`infra/test-order-cashflow-postgres-docker.ps1` creates disposable Order/Cashflow
databases, runs both services' tests/builds plus their PostgreSQL suites and
`:cashflow-service:orderCashflowPostgresTest`, and removes only its labelled
container and QA credential folder. The cross-service suite exercises real
Order HTTP pay → persisted outbox → Order HTTP adapter → Cashflow HTTP → real
PostgreSQL receipts, including redelivery. It seeds an unpaid sale fixture and
does not claim Gateway/Catalog/Table/Kitchen/Inventory acceptance.

The suite also forwards to real Cashflow and closes the HTTP response after a
successful commit. It verifies the unacknowledged outbox retries without another
receipt. Optional `-ReconciliationOutputDirectory <existing-QA-folder>` on the
harness exports completed payments and originating-inbox receipts after delivery
has quiesced. These snapshots use the isolated test administrator, contain QA
fixtures only, and do not prove production export authority or historical repair.

## Read-only reconciliation

For one tenant/branch and a common reconciliation cut, export COMPLETED Order
payments and immutable ORDER_PAYMENT cashbook rows. Use the originating inbox
(cashbook.event_id = inbox.event_id and matching tenant/branch), not all alias
inbox rows, to obtain orderId and paymentMethod. Keep the identity/content keys:
paymentId, tenantId, branchId, orderId, shiftId, paymentMethod, amount.
Map cashbook source_id to paymentId; legacy orderId fallbacks require manual
review, not fabricated payment attribution. Export from already-scoped runtime
transactions without bypassing RLS. No customer contact or credential is needed.

Run `python tools/reconcile_order_cashflow.py --order-payments <order.json> --cashbook <cashbook.json>`.
Exit 0 means the supplied snapshots agree by each payment's identity/content;
exit 2 identifies missing/unexpected/conflicting/duplicate records; exit 1 is
an invalid export. This command never writes to a database and does not certify
snapshots taken at different cuts. Review historical discrepancies separately.

Shift authorization/close-pay race, tendered/change money, fee/discount authority,
refund, bank webhook and Inventory are outside this T01 completion claim.
