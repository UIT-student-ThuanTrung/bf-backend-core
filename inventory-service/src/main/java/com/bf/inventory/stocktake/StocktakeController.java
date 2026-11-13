package com.bf.inventory.stocktake;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.api.InventoryModels.Page;
import com.bf.inventory.security.InventoryIdentity;
import jakarta.validation.Valid;
import io.swagger.v3.oas.annotations.Operation;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import static com.bf.inventory.stocktake.StocktakeModels.*;

@RestController
@RequestMapping("/api/v1/inventory/stocktakes")
public class StocktakeController {
    private final StocktakeService service;
    public StocktakeController(StocktakeService service){this.service=service;}
    @PostMapping
    @Operation(operationId="stocktakeCreate")
    public ResponseEntity<ApiResponse<Stocktake>> create(@AuthenticationPrincipal InventoryIdentity w,
            @RequestHeader("Idempotency-Key") UUID key,@Valid @RequestBody Create input){
        var result=service.create(w,key,input);
        return ResponseEntity.created(URI.create("/api/v1/inventory/stocktakes/"+result.stocktakeId()))
            .eTag(StocktakeService.etag(result)).body(ApiResponse.created(result,"RAW stocktake created"));
    }
    @GetMapping
    @Operation(operationId="stocktakeList")
    public ApiResponse<Page<Stocktake>> list(@AuthenticationPrincipal InventoryIdentity w,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){
        return ApiResponse.success(service.list(w,page,size));
    }
    @GetMapping("/{id}")
    @Operation(operationId="stocktakeGet")
    public ResponseEntity<ApiResponse<Stocktake>> get(@AuthenticationPrincipal InventoryIdentity w,@PathVariable UUID id){return response(service.get(w,id));}
    @PutMapping("/{id}/details/{detailId}")
    @Operation(operationId="stocktakeCount")
    public ResponseEntity<ApiResponse<Stocktake>> count(@AuthenticationPrincipal InventoryIdentity w,@PathVariable UUID id,
            @PathVariable UUID detailId,@RequestHeader(value="If-Match",required=false) String match,@Valid @RequestBody Count input){
        return response(service.count(w,id,detailId,match,input));
    }
    @PostMapping("/{id}/submit")
    @Operation(operationId="stocktakeSubmit")
    public ResponseEntity<ApiResponse<Stocktake>> submit(@AuthenticationPrincipal InventoryIdentity w,@PathVariable UUID id,
            @RequestHeader(value="If-Match",required=false) String match,@RequestHeader("Idempotency-Key") UUID key,@Valid @RequestBody Action input){return transition(w,id,match,key,"SUBMIT",input);}
    @PostMapping("/{id}/reject")
    @Operation(operationId="stocktakeReject")
    public ResponseEntity<ApiResponse<Stocktake>> reject(@AuthenticationPrincipal InventoryIdentity w,@PathVariable UUID id,
            @RequestHeader(value="If-Match",required=false) String match,@RequestHeader("Idempotency-Key") UUID key,@Valid @RequestBody Action input){return transition(w,id,match,key,"REJECT",input);}
    @PostMapping("/{id}/cancel")
    @Operation(operationId="stocktakeCancel")
    public ResponseEntity<ApiResponse<Stocktake>> cancel(@AuthenticationPrincipal InventoryIdentity w,@PathVariable UUID id,
            @RequestHeader(value="If-Match",required=false) String match,@RequestHeader("Idempotency-Key") UUID key,@Valid @RequestBody Action input){return transition(w,id,match,key,"CANCEL",input);}
    @PostMapping("/{id}/recount")
    @Operation(operationId="stocktakeRecount")
    public ResponseEntity<ApiResponse<Stocktake>> recount(@AuthenticationPrincipal InventoryIdentity w,@PathVariable UUID id,
            @RequestHeader(value="If-Match",required=false) String match,@RequestHeader("Idempotency-Key") UUID key,@Valid @RequestBody Action input){return transition(w,id,match,key,"RECOUNT",input);}
    @GetMapping("/{id}/review")
    @Operation(operationId="stocktakeReview")
    public ApiResponse<Review> review(@AuthenticationPrincipal InventoryIdentity w,@PathVariable UUID id){return ApiResponse.success(service.review(w,id,ReviewInput.defaults()));}
    /** Read-only quote with explicit overrides; neither count nor stock is changed. */
    @PostMapping("/{id}/review")
    @Operation(operationId="stocktakeReviewWithOverrides")
    public ApiResponse<Review> quote(@AuthenticationPrincipal InventoryIdentity w,@PathVariable UUID id,@Valid @RequestBody ReviewInput input){return ApiResponse.success(service.review(w,id,input));}
    @PostMapping("/{id}/approve")
    @Operation(operationId="stocktakeApprove")
    public ResponseEntity<ApiResponse<Stocktake>> approve(@AuthenticationPrincipal InventoryIdentity w,@PathVariable UUID id,
            @RequestHeader(value="If-Match",required=false) String match,@RequestHeader("Idempotency-Key") UUID key,@Valid @RequestBody Approve input){return response(service.approve(w,id,match,key,input));}
    private ResponseEntity<ApiResponse<Stocktake>> transition(InventoryIdentity w,UUID id,String match,UUID key,String action,Action input){return response(service.transition(w,id,match,key,action,input));}
    private static ResponseEntity<ApiResponse<Stocktake>> response(Stocktake result){return ResponseEntity.ok().eTag(StocktakeService.etag(result)).body(ApiResponse.success(result));}
}
