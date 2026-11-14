package com.bf.inventory.stocktake;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryExceptionHandler;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class StocktakeHttpTest {
    StocktakeService service;MockMvc mvc;
    @BeforeEach void setup(){
        service=mock(StocktakeService.class);
        mvc=MockMvcBuilders.standaloneSetup(new StocktakeController(service))
            .setCustomArgumentResolvers(new org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver())
            .setControllerAdvice(new InventoryExceptionHandler()).build();
    }
    @Test void rejectsMalformedScopeAndMissingIdempotencyBeforeService()throws Exception{
        mvc.perform(post("/api/v1/inventory/stocktakes").contentType(MediaType.APPLICATION_JSON).content("{\"scope\":\"ALL\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/inventory/stocktakes").header("Idempotency-Key",UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON).content("{\"scope\":\"BTP\"}")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
    @Test void refusesMissingPhysicalReconciliationBeforeApprove()throws Exception{
        mvc.perform(post("/api/v1/inventory/stocktakes/"+UUID.randomUUID()+"/approve").header("Idempotency-Key",UUID.randomUUID())
            .contentType(MediaType.APPLICATION_JSON).content("{\"reviewFingerprint\":\"abc\",\"valuation\":{\"unitCostOverrides\":{}}}"))
            .andExpect(status().isBadRequest());verifyNoInteractions(service);
    }
    @Test void exposesMachineReadableCheckpointErrorWithoutChangingEnvelope()throws Exception{
        when(service.create(any(),any(),any())).thenThrow(new InventoryException(409,"LEGACY_SOURCE_UNCERTIFIED","Scope is not certified"));
        mvc.perform(post("/api/v1/inventory/stocktakes").header("Idempotency-Key",UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON).content("{\"scope\":\"ALL\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(409)).andExpect(jsonPath("$.success").value(false))
            .andExpect(jsonPath("$.errors.errorCode").value("LEGACY_SOURCE_UNCERTIFIED"));
    }
    @Test void detailResponseIncludesEtagAndShadowMode()throws Exception{
        UUID id=UUID.randomUUID();
        var result=new StocktakeModels.Stocktake(id,UUID.randomUUID(),UUID.randomUUID(),StocktakeModels.Scope.ALL,null,"OPEN",2,
            UUID.randomUUID(),java.time.Instant.parse("2026-11-13T01:00:00Z"),0,UUID.randomUUID(),null,"SHADOW_UNCONFIGURED",java.util.List.of());
        when(service.get(isNull(),eq(id))).thenReturn(result);
        mvc.perform(get("/api/v1/inventory/stocktakes/"+id)).andExpect(status().isOk())
            .andExpect(header().string("ETag",StocktakeService.etag(result)))
            .andExpect(jsonPath("$.data.thresholdMode").value("SHADOW_UNCONFIGURED"))
            .andExpect(jsonPath("$.data.tenantId").value(result.tenantId().toString()))
            .andExpect(jsonPath("$.data.branchId").value(result.branchId().toString()));
    }
}
