package com.bf.order.api;

import com.bf.order.domain.OrderLookup;
import com.bf.order.domain.Order;
import java.time.LocalDate;
import com.bf.common.dto.ApiResponse;
import com.bf.order.api.OrderApi.ApplyDiscountInput;
import com.bf.order.api.OrderApi.ApplyServiceFeeInput;
import com.bf.order.api.OrderApi.ApprovedDiscountInput;
import com.bf.order.api.OrderApi.SentCancellation;
import com.bf.order.domain.SentItemChange.Fact;
import com.bf.order.api.OrderApi.Create;
import com.bf.order.api.OrderApi.DemoDiscountAvailability;
import com.bf.order.api.OrderApi.EqualBillRequest;
import com.bf.order.api.OrderApi.ItemInput;
import com.bf.order.api.OrderApi.MergeOrderInput;
import com.bf.order.api.OrderApi.MoveTableInput;
import com.bf.order.api.OrderApi.Operation;
import com.bf.order.api.OrderApi.PaymentInput;
import com.bf.order.api.OrderApi.Result;
import com.bf.order.api.OrderApi.Send;
import com.bf.order.api.OrderApi.SplitOrderInput;
import com.bf.order.api.OrderApi.TakeawayTicket;
import com.bf.order.api.OrderApi.View;
import com.bf.order.domain.OrderFailure;
import com.bf.order.dto.request.RefundOrderRequest;
import com.bf.order.integration.ItemPinClient.DiscountApprover;
import com.bf.order.persistence.BillAllocation;
import com.bf.order.print.ReceiptPrintService;
import com.bf.order.service.OrderService;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {
    private final OrderService service;
    private final ReceiptPrintService printService;

    public OrderController(OrderService service, ReceiptPrintService printService) {
        this.service = service;
        this.printService = printService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ResponseEntity<ApiResponse<Result>> create(
            @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody Create input) {
        return result(201, service.create(key, input));
    }

    @GetMapping("/lookup")
    @io.swagger.v3.oas.annotations.Operation(summary = "Branch orders or pending VietQR credits for owner and manager",
            description = "Search by order ID prefix, takeaway number or review reference. First 20 rows plus one lookahead.")
    public ApiResponse<List<OrderLookup>> lookup(
            @RequestParam(defaultValue = "false") boolean reviews,
            @RequestParam(defaultValue = "") String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "false") boolean management,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) Order.Status status,
            @RequestParam(required = false) Order.Type orderType,
            @RequestParam(required = false) UUID tableId,
            @RequestParam(required = false) UUID createdBy,
            @RequestParam(required = false) UUID paidBy,
            @RequestParam(required = false) String method) {
        var filters = management ? new OrderLookup.Filters(from, to, status, orderType,
                tableId, createdBy, paidBy, method) : null;
        return ApiResponse.success(service.lookup(reviews, search, page, filters));
    }

    @GetMapping("/takeaway-queue")
    public ApiResponse<List<TakeawayTicket>> takeawayQueue() {
        return ApiResponse.success(service.takeawayQueue());
    }

    @GetMapping("/{orderId}")
    public ResponseEntity<ApiResponse<View>> get(@PathVariable UUID orderId) {
        var view = service.get(orderId);
        return ResponseEntity.ok().eTag(etag(view.version())).body(ApiResponse.success(view));
    }

    @PostMapping("/{orderId}/items")
    public ResponseEntity<ApiResponse<Result>> add(
            @PathVariable UUID orderId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody ItemInput input) {
        return result(200, service.add(orderId, version(version), key, input));
    }

    @PutMapping("/{orderId}/items/{orderItemId}")
    public ResponseEntity<ApiResponse<Result>> replace(
            @PathVariable UUID orderId,
            @PathVariable UUID orderItemId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody ItemInput input) {
        return result(200, service.replace(orderId, orderItemId, version(version), key, input));
    }

    @DeleteMapping("/{orderId}/items/{orderItemId}")
    public ResponseEntity<ApiResponse<Result>> remove(
            @PathVariable UUID orderId,
            @PathVariable UUID orderItemId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key) {
        return result(200, service.remove(orderId, orderItemId, version(version), key));
    }

    @PostMapping("/{orderId}/discard")
    public ResponseEntity<ApiResponse<Result>> discard(
            @PathVariable UUID orderId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @RequestBody(required = false) DiscardRequest body) {
        return result(200, service.discard(orderId, version(version), key, body == null ? null : body.reason()));
    }

    @PostMapping("/{orderId}/send-to-kitchen")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ResponseEntity<ApiResponse<Result>> send(
            @PathVariable UUID orderId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody Send input) {
        return result(202, service.send(orderId, version(version), key, input));
    }

    @PostMapping("/{orderId}/discounts")
    public ResponseEntity<ApiResponse<Result>> applyDiscounts(
            @PathVariable UUID orderId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody ApplyDiscountInput input) {
        return result(200, service.applyDiscounts(orderId, version(version), key, input));
    }

    @GetMapping("/{orderId}/demo-discounts")
    public ResponseEntity<ApiResponse<DemoDiscountAvailability>> demoDiscountAvailability(@PathVariable UUID orderId) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(ApiResponse.success(new DemoDiscountAvailability(service.demoDiscountsAvailable(orderId))));
    }

    @PostMapping("/{orderId}/demo-discounts")
    public ResponseEntity<ApiResponse<Result>> applyDemoDiscounts(
            @PathVariable UUID orderId,
            @RequestHeader("If-Match") String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody ApplyDiscountInput input) {
        return result(200, service.applyDemoDiscounts(orderId, version(version), key, input));
    }

    @GetMapping("/{orderId}/discount-approvers")
    public ResponseEntity<ApiResponse<List<DiscountApprover>>> demoDiscountApprovers(@PathVariable UUID orderId) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(ApiResponse.success(service.demoDiscountApprovers(orderId)));
    }

    @PostMapping("/{orderId}/discount-approval")
    public ResponseEntity<ApiResponse<Result>> approveDiscounts(
            @PathVariable UUID orderId,
            @RequestHeader("If-Match") String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody ApprovedDiscountInput input) {
        return result(200, service.approveDiscounts(orderId, version(version), key, input));
    }

    @PostMapping("/{orderId}/service-fee")
    public ResponseEntity<ApiResponse<Result>> applyServiceFee(
            @PathVariable UUID orderId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody ApplyServiceFeeInput input) {
        return result(200, service.applyServiceFee(orderId, version(version), key, input));
    }

    @GetMapping("/{orderId}/equal-bills")
    @io.swagger.v3.oas.annotations.Operation(
            description = "People is zero for an unsplit order. Paid totals are keyed by one-based bill"
                    + " number. Missing entries have no completed payment.")
    public ApiResponse<BillAllocation.Breakdown> bills(@PathVariable UUID orderId) {
        return ApiResponse.success(service.bills(orderId));
    }

    @PostMapping("/{orderId}/equal-bills")
    @io.swagger.v3.oas.annotations.Operation(
            description = "Confirm the displayed whole-dong allocation on a dine-in order. Requires"
                    + " If-Match. Earlier bills receive one extra dong until the remainder is exhausted."
                    + " The first completed payment freezes the allocation.")
    public ResponseEntity<ApiResponse<Result>> confirmBills(
            @PathVariable UUID orderId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody EqualBillRequest input) {
        return result(200, service.confirmBills(orderId, version(version), key, input));
    }

    @PostMapping("/{orderId}/pay")
    @io.swagger.v3.oas.annotations.Operation(
            summary = "Record one Order payment",
            description =
                    "Commits a payment and its Cashflow outbox event atomically, including partial"
                        + " settlements. Select a bill number when equal bills are confirmed."
                        + " VietQR requires bank reconciliation. Payment never triggers stock consumption."
                        + " Retry the same"
                        + " Idempotency-Key and content to replay the original result. After the"
                        + " first completed payment, financial edits are locked; additional valid"
                        + " payments remain allowed. Downstream delivery is asynchronous.")
    public ResponseEntity<ApiResponse<Result>> pay(
            @PathVariable UUID orderId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody PaymentInput input) {
        return result(200, service.pay(orderId, version(version), key, input));
    }

    @PostMapping("/{orderId}/refund")
    @io.swagger.v3.oas.annotations.Operation(
            summary = "Record a full financial refund for a paid Order",
            description =
                    "An OWNER or MANAGER can refund a paid order or its remaining balance in an open shift. Order records"
                        + " the refund against the original payment methods and enqueues Cashflow outflows."
                        + " Cashflow delivery is asynchronous. Ingredient balances are unaffected."
                        + " For a single VietQR payment, record the completed manual transfer with"
                        + " manualQrRefundReference. Send If-Match and Idempotency-Key. Retry with"
                        + " the same headers and body to recover the original result.")
    public ResponseEntity<ApiResponse<Result>> refund(
            @PathVariable UUID orderId,
            @io.swagger.v3.oas.annotations.Parameter(required = true)
                    @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody RefundOrderRequest input) {
        return result(200, service.refund(orderId, version(version), key, input));
    }

    @PostMapping("/{orderId}/release-table")
    public ResponseEntity<ApiResponse<Result>> releaseTable(
            @PathVariable UUID orderId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key) {
        return result(200, service.releaseTable(orderId, version(version), key));
    }

    @GetMapping("/{orderId}/items/{orderItemId}/preparation")
    public ResponseEntity<ApiResponse<List<Fact>>> preparation(
            @PathVariable UUID orderId, @PathVariable UUID orderItemId) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(ApiResponse.success(service.preparation(orderId, orderItemId)));
    }

    @PostMapping("/{orderId}/items/{orderItemId}/cancel")
    public ResponseEntity<ApiResponse<Result>> cancelItem(
            @PathVariable UUID orderId,
            @PathVariable UUID orderItemId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody SentCancellation input) {
        return result(200, service.requestCancellation(orderId, orderItemId, version(version), key, input));
    }

    @PostMapping("/{orderId}/move-table")
    public ResponseEntity<ApiResponse<Result>> moveTable(
            @PathVariable UUID orderId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody MoveTableInput input) {
        return result(200, service.moveTable(orderId, version(version), key, input));
    }

    @PostMapping("/{orderId}/merge")
    public ResponseEntity<ApiResponse<Result>> merge(
            @PathVariable UUID orderId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody MergeOrderInput input) {
        return result(200, service.merge(orderId, version(version), key, input));
    }

    @PostMapping("/{orderId}/move-items")
    public ResponseEntity<ApiResponse<Result>> moveItems(
            @PathVariable UUID orderId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody SplitOrderInput input) {
        return result(200, service.moveItems(orderId, version(version), key, input));
    }

    @PostMapping("/{orderId}/split")
    public ResponseEntity<ApiResponse<Result>> split(
            @PathVariable UUID orderId,
            @RequestHeader(value = "If-Match", required = false) String version,
            @RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody SplitOrderInput input) {
        return result(200, service.split(orderId, version(version), key, input));
    }

    @GetMapping("/{orderId}/print/receipt")
    public ApiResponse<ReceiptPrintService.PrintReceiptResponse> printReceipt(
            @PathVariable UUID orderId,
            @RequestParam(value = "reprint", required = false, defaultValue = "false")
                    boolean reprint,
            @RequestParam(value = "paperWidth", required = false, defaultValue = "MM_80")
                    String paperWidth) {
        return ApiResponse.success(
                printService.formatReceipt(
                        orderId,
                        "RECEIPT",
                        new ReceiptPrintService.PrintReceiptRequest(
                                paperWidth, reprint, null, null, null, null, null, false)));
    }

    @PostMapping("/{orderId}/print/receipt")
    public ApiResponse<ReceiptPrintService.PrintReceiptResponse> enqueueReceiptPrint(
            @PathVariable UUID orderId,
            @RequestBody(required = false) ReceiptPrintService.PrintReceiptRequest request) {
        var effective =
                request != null
                        ? request
                        : new ReceiptPrintService.PrintReceiptRequest(
                                "MM_80", false, null, null, null, null, null, true);
        return ApiResponse.success(printService.formatReceipt(orderId, "RECEIPT", effective));
    }

    @GetMapping("/{orderId}/print/pre-bill")
    public ApiResponse<ReceiptPrintService.PrintReceiptResponse> printPreBill(
            @PathVariable UUID orderId,
            @RequestParam(value = "reprint", required = false, defaultValue = "false")
                    boolean reprint,
            @RequestParam(value = "paperWidth", required = false, defaultValue = "MM_80")
                    String paperWidth) {
        return ApiResponse.success(
                printService.formatReceipt(
                        orderId,
                        "PRE_BILL",
                        new ReceiptPrintService.PrintReceiptRequest(
                                paperWidth, reprint, null, null, null, null, null, false)));
    }

    @PostMapping("/{orderId}/print/pre-bill")
    public ApiResponse<ReceiptPrintService.PrintReceiptResponse> enqueuePreBillPrint(
            @PathVariable UUID orderId,
            @RequestBody(required = false) ReceiptPrintService.PrintReceiptRequest request) {
        var effective =
                request != null
                        ? request
                        : new ReceiptPrintService.PrintReceiptRequest(
                                "MM_80", false, null, null, null, null, null, true);
        return ApiResponse.success(printService.formatReceipt(orderId, "PRE_BILL", effective));
    }

    @GetMapping("/{orderId}/operations/{operationId}")
    public ApiResponse<Operation> operation(
            @PathVariable UUID orderId, @PathVariable UUID operationId) {
        return ApiResponse.success(service.operation(orderId, operationId));
    }

    private ResponseEntity<ApiResponse<Result>> result(int code, Result result) {
        var body =
                code == 201
                        ? ApiResponse.created(result, "Order created")
                        : ApiResponse.success(result);
        return ResponseEntity.status(code).eTag(etag(result.order().version())).body(body);
    }

    static String etag(int version) {
        return "\"" + version + "\"";
    }

    static int version(String value) {
        if (value == null) {
            throw new OrderFailure(428, "IF_MATCH_REQUIRED");
        }
        if (!value.matches("\"[0-9]+\"")) {
            throw new OrderFailure(400, "INVALID_IF_MATCH");
        }
        try {
            return Integer.parseInt(value.substring(1, value.length() - 1));
        } catch (NumberFormatException ex) {
            throw new OrderFailure(400, "INVALID_IF_MATCH");
        }
    }
}
