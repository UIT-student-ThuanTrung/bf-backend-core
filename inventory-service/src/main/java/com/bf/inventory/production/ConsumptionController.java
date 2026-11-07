package com.bf.inventory.production;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.security.InventoryIdentity;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import static com.bf.inventory.production.ProductionModels.*;

/** Trusted Order ingress. No public/manual endpoint can impersonate the business trigger. */
@RestController @RequestMapping("/internal/inventory/consumptions")
public class ConsumptionController {
    private final ProductionService service;private final ProductionRecipeClient recipes;
    public ConsumptionController(ProductionService service,ProductionRecipeClient recipes){this.service=service;this.recipes=recipes;}
    @PostMapping public ApiResponse<Document> post(@AuthenticationPrincipal InventoryIdentity who,@Valid @RequestBody Consumption request){
        var prior=service.priorConsumption(who,request);if(prior!=null)return ApiResponse.success(prior);
        var snapshot=recipes.consumption(who,request); // No database transaction held across HTTP.
        return ApiResponse.success(service.consume(who,request,snapshot));
    }
}
