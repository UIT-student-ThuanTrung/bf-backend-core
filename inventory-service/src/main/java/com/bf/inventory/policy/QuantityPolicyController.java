package com.bf.inventory.policy;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.security.InventoryIdentity;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import io.swagger.v3.oas.annotations.Operation;
import static com.bf.inventory.policy.QuantityPolicyModels.*;

@RestController
@RequestMapping("/api/v1/inventory/consumption-policies")
@io.swagger.v3.oas.annotations.responses.ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="400",description="Invalid input or operation key"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="401",description="Trusted identity required"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="403",description="Role denied or independent approver required"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="404",description="Resource missing in current scope"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="409",description="Content/state/unit transition conflict"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="412",description="Stale policy ETag"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="422",description="Unsupported or unrepresentable policy"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="428",description="If-Match required")
})
public class QuantityPolicyController {
    private final QuantityPolicyService service;
    public QuantityPolicyController(QuantityPolicyService service) { this.service=service; }
    @PostMapping
    @Operation(operationId="quantityPolicyCreate",summary="US-18 propose an explicit RAW ingredient quantity policy; never activates stock consumption")
    @io.swagger.v3.oas.annotations.responses.ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="201",description="New immutable draft created"),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode="200",description="Original draft replayed")
    })
    public ResponseEntity<ApiResponse<View>> create(@AuthenticationPrincipal InventoryIdentity who,
            @RequestHeader("Idempotency-Key") String key,@Valid @RequestBody Proposal input) {
        var result=service.create(who,key,input);
        return ResponseEntity.status(result.replayed()?200:201).eTag(etag(result.policy()))
                .body(ApiResponse.success(result.policy()));
    }
    @GetMapping("/{id}")
    @Operation(operationId="quantityPolicyGet",summary="Read scoped quantity policy proposal and approval evidence")
    public ResponseEntity<ApiResponse<View>> get(@AuthenticationPrincipal InventoryIdentity who,@PathVariable UUID id) {
        var view=service.get(who,id);return ResponseEntity.ok().eTag(etag(view)).body(ApiResponse.success(view));
    }
    @PostMapping("/{id}/submissions")
    @Operation(operationId="quantityPolicySubmit",summary="Submit immutable quantity policy content for approval")
    public ResponseEntity<ApiResponse<View>> submit(@AuthenticationPrincipal InventoryIdentity who,@PathVariable UUID id,
            @RequestHeader(value="If-Match",required=false) String match,@RequestHeader("Idempotency-Key") String key) {
        var result=service.submit(who,id,match,key);return ResponseEntity.ok().eTag(etag(result.policy())).body(ApiResponse.success(result.policy()));
    }
    @PostMapping("/{id}/approvals")
    @Operation(operationId="quantityPolicyApprove",summary="OWNER approval only; first-policy self-approval requires no stock history across any branch")
    public ResponseEntity<ApiResponse<View>> approve(@AuthenticationPrincipal InventoryIdentity who,@PathVariable UUID id,
            @RequestHeader(value="If-Match",required=false) String match,@RequestHeader("Idempotency-Key") String key,
            @Valid @RequestBody Approval input) {
        var result=service.approve(who,id,match,key,input);return ResponseEntity.ok().eTag(etag(result.policy())).body(ApiResponse.success(result.policy()));
    }
    private String etag(View view) { return "\""+view.version()+"\""; }
}
