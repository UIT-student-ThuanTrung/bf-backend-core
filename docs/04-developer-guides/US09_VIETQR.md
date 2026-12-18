# US-09 VietQR

VietQR.vn creates a dynamic QR for the outstanding balance of an existing Order. POS renders the returned QR payload and polls the session. A credit received through VietQR Transaction Sync can complete the order only when it matches the saved session and the entire remaining balance. The existing Order Cashflow outbox continues to deliver the new payment.

## Configuration

- Configure the Auth service with `AUTH_PAYMENT_WEBHOOK_KEY`, `AUTH_VIETQR_URL`, `AUTH_VIETQR_USERNAME` and `AUTH_VIETQR_PASSWORD`. The default base URL points to provider test. Use HTTPS. The default bank mapping is MB and BIDV. The Auth property `auth.vietqr.bank-codes` accepts a Spring map of six-digit BINs to the corresponding VietQR bank codes for provisioned banks.
- Set the same `VIETQR_AUTH_INTERNAL_SECRET` in Gateway, Order and Auth. Set a different `VIETQR_CALLBACK_FORWARD_SECRET` in Gateway and Order. Store these values outside source control. Gateway and Order also need the same existing Gateway credential.
- Make the provider-facing Gateway URLs available over HTTPS. Register `/vietqr/{tenantId}/{branchId}/api/token_generate` and `/vietqr/{tenantId}/{branchId}/bank/api/transaction-sync` for that merchant connection. Use the branch UUID as the inbound Basic username. Set a separate, deployment-managed password in Auth using `AUTH_VIETQR_CALLBACK_PASSWORDS`, a Spring map such as `{'tenantUuid:branchUuid':'deployment-managed-password'}`. Use a generated password of at least 24 characters. Gateway verifies the provider's temporary bearer via Auth before sending a credit to Order with server-owned scope headers.
- Apply Auth migrations V18 and V19 and Order migration V4. Where the Order runtime user has an explicit table allowlist, grant SELECT and INSERT on `order_vietqr_requests`, and SELECT, INSERT and UPDATE on `order_vietqr_sessions` and `order_vietqr_transfers`. All three tables enforce scoped PostgreSQL row-level security.

The owner starts verification through `POST /api/v1/auth/branches/{branchId}/payment-settings/vietqr-verification`. A new session requires exactly 2,000 VND. Migration V31 stores the required amount per session. Sessions created before the migration still require 1,000 VND. After a matching callback, the owner can enable VietQR in the US-38 settings. A sandbox test or test double must only use a sandbox account. Before going live, use production credentials and confirm a real test transfer against the linked production account.

## SePay as a provider

SePay is selected per branch. Register each branch's linked SePay account in Auth. The Owner saves that bank and receiving account in Payment Settings, then transfers the exact verification amount displayed with the QR and enables VietQR after the callback. Other branches can keep their VietQR Pro connection. POS and guest checkout still record the payment method as VietQR.

The production Compose file loads `infra/secrets/sepay.yml` through the existing read-only keys mount. For development use Auth's local configuration override or `SPRING_APPLICATION_JSON`. Keep deployment secrets outside Git. Use the branch's actual bank BIN, SePay webhook bank name and linked account number. For a bank connection that requires an official virtual account, set `virtual-account` and have the Owner save that VA as the receiving account. The QR format always includes the `SEVQR` prefix required by VietinBank. The API token and account UUID must belong to the same SePay company and environment.

```yaml
auth:
  sepay:
    branches:
      "[<tenant-uuid>:<branch-uuid>]":
        bank-bin: "<six-digit-bin>"
        bank-name: "<SePay webhook gateway name>"
        account-number: "<linked bank account number>"
        # virtual-account: "<official VA, when required>"
        bank-account-id: "<SePay API v2 bank account UUID>"
        sandbox: false # Set true with a Test mode account, API token and webhook.
        webhook-secret: "<unique branch HMAC key, at least 32 characters>"
        api-token: "<SePay API v2 token with transaction read access>"
```

- Set `AUTH_PAYMENT_WEBHOOK_KEY`, `VIETQR_AUTH_INTERNAL_SECRET` and `VIETQR_CALLBACK_FORWARD_SECRET` as described above. SePay does not use the VietQR Pro API username, password or callback password.
- In SePay add a webhook to `https://<gateway>/sepay/<tenant-uuid>/<branch-uuid>/webhook`. Select the exact linked account or VA, **Tiền vào**, JSON and **HMAC-SHA256**. Enter the branch HMAC key from configuration. Leave **Chỉ gửi khi có mã thanh toán** and the prefix filter off. Backend matches references from the signed bank memo. Configure ingress to forward this URL to API Gateway.
- Test via SePay Test mode before configuring the production account. A generic provider probe only checks delivery. Use a simulated credit with the displayed reference and matching account, amount, and a bank reference to test verification or checkout. SePay credits without a bank reference require manual handling because the webhook and transaction API use different transaction IDs.
- For a branch switching providers, complete or cancel outstanding QR sessions first, then reverify before enabling SePay. Existing references keep using their original provider for reconciliation.

[SePay webhook setup](https://developer.sepay.vn/vi/sepay-webhooks/tao-webhook) · [SePay Test mode](https://developer.sepay.vn/vi/sepay-webhooks/test-mode/bat-dau-nhanh)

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
