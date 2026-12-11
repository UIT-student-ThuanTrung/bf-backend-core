# US-09 VietQR

VietQR.vn creates a dynamic QR for the outstanding balance of an existing Order. POS renders the returned QR payload and polls the session. A credit received through VietQR Transaction Sync can complete the order only when it matches the saved session and the entire remaining balance. The existing Order Cashflow outbox continues to deliver the new payment.

## Configuration

- Configure the Auth service with `AUTH_PAYMENT_WEBHOOK_KEY`, `AUTH_VIETQR_URL`, `AUTH_VIETQR_USERNAME` and `AUTH_VIETQR_PASSWORD`. The default base URL points to provider test. Use HTTPS. The default bank mapping is MB and BIDV. The Auth property `auth.vietqr.bank-codes` accepts a Spring map of six-digit BINs to the corresponding VietQR bank codes for provisioned banks.
- Set the same `VIETQR_AUTH_INTERNAL_SECRET` in Gateway, Order and Auth. Set a different `VIETQR_CALLBACK_FORWARD_SECRET` in Gateway and Order. Store these values outside source control. Gateway and Order also need the same existing Gateway credential.
- Make the provider-facing Gateway URLs available over HTTPS. Register `/vietqr/{tenantId}/{branchId}/api/token_generate` and `/vietqr/{tenantId}/{branchId}/bank/api/transaction-sync` for that merchant connection. Use the branch UUID as the inbound Basic username. Set a separate, deployment-managed password in Auth using `AUTH_VIETQR_CALLBACK_PASSWORDS`, a Spring map such as `{'tenantUuid:branchUuid':'deployment-managed-password'}`. Use a generated password of at least 24 characters. Gateway verifies the provider's temporary bearer via Auth before sending a credit to Order with server-owned scope headers.
- Apply Auth migrations V18 and V19 and Order migration V4. Where the Order runtime user has an explicit table allowlist, grant SELECT and INSERT on `order_vietqr_requests`, and SELECT, INSERT and UPDATE on `order_vietqr_sessions` and `order_vietqr_transfers`. All three tables enforce scoped PostgreSQL row-level security.

The owner starts verification through `POST /api/v1/auth/branches/{branchId}/payment-settings/vietqr-verification`. It generates a 1,000 VND test session. After a matching callback, the owner can enable VietQR in the US-38 settings. A sandbox test or test double must only use a sandbox account. Before going live, use production credentials and confirm a real test transfer against the linked production account.

## POS and reconciliation

| Request | Purpose |
| --- | --- |
| `POST /api/v1/orders/{orderId}/vietqr` with `Idempotency-Key` | Create a QR for the current outstanding balance. A retry with the original key returns the original session. Use a new key when requesting a replacement. |
| `GET /api/v1/orders/{orderId}/vietqr/{reference}` | Read session status and the QR while usable. The POS should poll Order until completion or expiration. |
| `DELETE /api/v1/orders/{orderId}/vietqr/{reference}` | Cancel the session when switching methods. |
| `GET /api/v1/orders/{orderId}/vietqr/{reference}/receipts` | Inspect credited transfers and reconciliation reasons. |
| `POST /api/v1/orders/{orderId}/vietqr/{reference}/reconcile` with a reason | Owner or Manager looks up missing provider transactions. A unique verified credit that matches the session and order can be applied and audited. |

The app's QR session expires after 10 minutes. A transfer can still arrive at the bank. Late delivery, amount mismatch, closed shift, changed order or a canceled session is recorded for review. Underpayments, overpayments, multiple credits and transfers made after expiry require accounting review. Refund execution is outside this flow.

## Provider contract

- [Generate VietQR Code](https://api.vietqr.vn/vi/api-vietqr-callback/goi-api-generate-vietqr-code)
- [Get Token and Transaction Sync](https://api-v2.vietqr.vn/api-vietqr-callback)
- [Check Transaction](https://api.vietqr.vn/vi/cac-dich-vu-api-khac/vietqr-refund-apis/goi-api-check-transaction)
