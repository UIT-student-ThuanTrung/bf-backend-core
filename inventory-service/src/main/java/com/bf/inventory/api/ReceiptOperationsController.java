package com.bf.inventory.api;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.security.InventoryIdentity;
import com.bf.inventory.service.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/stock-receipts")
public class ReceiptOperationsController {
    public record AdjustmentQuote(@NotNull UUID replacementReceiptId,@NotBlank @Size(max=500) String reason){}
    private final ReceiptAdjustmentService adjustments;private final PurchaseService purchases;private final ReceiptApprovalClient approvals;
    private final ReceiptOutbox outbox;private final ReceiptOutboxDispatcher dispatcher;
    public ReceiptOperationsController(ReceiptAdjustmentService adjustments,PurchaseService purchases,ReceiptApprovalClient approvals,ReceiptOutbox outbox,ReceiptOutboxDispatcher dispatcher){this.adjustments=adjustments;this.purchases=purchases;this.approvals=approvals;this.outbox=outbox;this.dispatcher=dispatcher;}
    @PostMapping("/{id}/adjustment-quote") public ApiResponse<String> quote(@AuthenticationPrincipal InventoryIdentity who,@PathVariable UUID id,@Valid @RequestBody AdjustmentQuote input){return ApiResponse.success(adjustments.fingerprint(who,id,input.replacementReceiptId(),input.reason()));}
    @PostMapping("/{id}/adjust") public ApiResponse<ReceiptAdjustmentService.Adjustment> adjust(@AuthenticationPrincipal InventoryIdentity who,@PathVariable UUID id,@Valid @RequestBody ReceiptAdjustmentService.Input input){
        var prior=adjustments.existing(who,id,input);if(prior!=null)return ApiResponse.success(prior);
        String fingerprint=adjustments.fingerprint(who,id,input.replacementReceiptId(),input.reason());
        var adjustmentGrant=approvals.verifyGrant(who,input.approvalId(),id,fingerprint,"RECEIPT_ADJUST");if(adjustmentGrant==null)throw new InventoryException(403,"Adjustment approval required");
        var quote=purchases.quote(who,input.replacementReceiptId());var priceGrant=quote.warnings().stream().anyMatch(com.bf.inventory.api.PurchaseModels.Warning::approvalRequired)?approvals.verifyGrant(who,input.priceApprovalId(),input.replacementReceiptId(),quote.fingerprint(),"RECEIPT_PRICE_VARIANCE"):null;
        return ApiResponse.success(adjustments.adjust(who,id,input,fingerprint,quote.fingerprint(),priceGrant!=null,adjustmentGrant.expiresAt(),priceGrant==null?null:priceGrant.expiresAt()));
    }
    @PostMapping("/outbox/dispatch") public ApiResponse<Integer> dispatch(@AuthenticationPrincipal InventoryIdentity who){return ApiResponse.success(dispatcher.dispatch(who));}
    @GetMapping("/outbox") public ApiResponse<java.util.List<ReceiptOutbox.EventStatus>> events(@AuthenticationPrincipal InventoryIdentity who,@RequestParam(defaultValue="DEAD") String status){return ApiResponse.success(outbox.events(who,status));}
    @PostMapping("/outbox/{id}/replay") public ApiResponse<Void> replay(@AuthenticationPrincipal InventoryIdentity who,@PathVariable UUID id){outbox.replay(who,id);return ApiResponse.success(null);}
}
