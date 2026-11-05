package com.bf.inventory.api;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.api.InventoryModels.Page;
import com.bf.inventory.api.StockQueryModels.*;
import com.bf.inventory.security.InventoryIdentity;
import com.bf.inventory.service.StockQueryService;
import io.swagger.v3.oas.annotations.Operation;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class StockQueryController {
    private final StockQueryService service;
    public StockQueryController(StockQueryService service) { this.service=service; }
    @Operation(summary="US-45 UC-30 Current branch balances",description="No balance row is displayed as quantity zero without inserting data. stockValue is current quantity times tenant average cost, rounded to VND; belowMin means quantity strictly less than the explicitly configured minStock.")
    @GetMapping("/stock-balances")
    public ApiResponse<Page<Balance>> balances(@AuthenticationPrincipal InventoryIdentity who,
            @RequestParam(defaultValue="") String q,@RequestParam(required=false) Boolean isActive,
            @RequestParam(required=false) Boolean belowMin,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return ApiResponse.success(service.balances(who,q,isActive,belowMin,page,size));
    }
    @Operation(summary="US-45 UC-30 Ingredient balance in verified branch")
    @GetMapping("/stock-balances/{ingredientId}")
    public ApiResponse<Balance> balance(@AuthenticationPrincipal InventoryIdentity who,@PathVariable UUID ingredientId) {
        return ApiResponse.success(service.balance(who,ingredientId));
    }
    @Operation(summary="US-45 UC-30 Immutable stock card",description="Time interval is [from,to), UTC. movementId is a decimal string to preserve BIGINT precision. Filters never recalculate balanceAfter.")
    @GetMapping("/stock-movements")
    public ApiResponse<Page<Movement>> movements(@AuthenticationPrincipal InventoryIdentity who,@RequestParam UUID ingredientId,
            @RequestParam(required=false) String reason,@RequestParam(required=false) Instant from,@RequestParam(required=false) Instant to,
            @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size) {
        return ApiResponse.success(service.movements(who,ingredientId,reason,from,to,page,size));
    }
    @Operation(summary="US-45 UC-30 Export all matching balances to XLSX",description="Uses the same branch permissions and filters as listing, independently of pagination. Exceeding the configured export limit returns 400; never silently truncates.")
    @GetMapping(value="/stock-balances/export",produces="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    public ResponseEntity<byte[]> exportBalances(@AuthenticationPrincipal InventoryIdentity who,@RequestParam(defaultValue="") String q,
            @RequestParam(required=false) Boolean isActive,@RequestParam(required=false) Boolean belowMin) {
        return workbook(service.exportBalances(who,q,isActive,belowMin),"stock-balances.xlsx");
    }
    @Operation(summary="US-45 UC-30 Export stock card to XLSX")
    @GetMapping(value="/stock-movements/export",produces="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    public ResponseEntity<byte[]> exportMovements(@AuthenticationPrincipal InventoryIdentity who,@RequestParam UUID ingredientId,
            @RequestParam(required=false) String reason,@RequestParam(required=false) Instant from,@RequestParam(required=false) Instant to) {
        return workbook(service.exportMovements(who,ingredientId,reason,from,to),"stock-movements.xlsx");
    }
    private ResponseEntity<byte[]> workbook(byte[] data,String name) {
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=\""+name+"\"")
            .header("Cache-Control","no-store").body(data);
    }
}
