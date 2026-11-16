package com.bf.inventory.api;

import com.bf.inventory.api.InventoryModels.*;
import com.bf.inventory.service.InventoryService;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class InventoryHttpTest {
    MockMvc mvc; InventoryService service; UUID id=UUID.randomUUID();
    @BeforeEach void setup() {
        service=mock(InventoryService.class);
        mvc=MockMvcBuilders.standaloneSetup(new IngredientController(service))
            .setCustomArgumentResolvers(new org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver())
            .setControllerAdvice(new InventoryExceptionHandler()).build();
    }
    @Test void invalidCreateIsRejectedBeforeService() throws Exception {
        mvc.perform(post("/api/v1/ingredients").contentType(MediaType.APPLICATION_JSON).content("""
          {"ingredientCode":"TEA","name":"","baseUnit":"g","minStock":-1,"units":[]}
          """)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false));
        verifyNoInteractions(service);
    }
    @Test void openingRejectsExcessPrecisionAndZero() throws Exception {
        for(String qty:List.of("0","1.0001","1000000000")) {
            mvc.perform(post("/api/v1/ingredients/"+id+"/opening-stock").contentType(MediaType.APPLICATION_JSON)
                .content("{\"confirmKey\":\""+UUID.randomUUID()+"\",\"quantity\":"+qty+",\"unitCost\":1}"))
                .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }
    @Test void getReturnsEnvelopeAndEtag() throws Exception {
        var ingredient=new Ingredient(id,UUID.randomUUID(),"TEA","Tea","RAW","g",null,null,BigDecimal.ZERO,BigDecimal.ZERO,true,4,List.of());
        when(service.get(isNull(),eq(id))).thenReturn(ingredient);
        mvc.perform(get("/api/v1/ingredients/"+id)).andExpect(status().isOk()).andExpect(header().string("ETag",InventoryService.etag(ingredient)))
            .andExpect(jsonPath("$.data.ingredientId").value(id.toString())).andExpect(jsonPath("$.success").value(true));
    }
    @Test void patchAllowsOmittedFields() throws Exception {
        var ingredient=new Ingredient(id,UUID.randomUUID(),"TEA","Tea","RAW","g",null,null,BigDecimal.ZERO,BigDecimal.ZERO,false,1,List.of());
        when(service.patch(isNull(),eq(id),eq("\"old\""),any())).thenReturn(ingredient);
        mvc.perform(patch("/api/v1/ingredients/"+id).header("If-Match","\"old\"").contentType(MediaType.APPLICATION_JSON).content("{\"isActive\":false}"))
            .andDo(result -> { if (result.getResolvedException()!=null) throw new AssertionError(result.getResolvedException()); })
            .andExpect(status().isOk());
    }
    @Test void databaseFailuresKeepInventoryStatusAndSafeMessages() throws Exception {
        doThrow(new org.springframework.dao.DataIntegrityViolationException("private SQL detail")).when(service).get(isNull(),eq(id));
        mvc.perform(get("/api/v1/ingredients/"+id)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Inventory constraint conflict"));
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("private connection detail")).when(service).get(isNull(),eq(id));
        mvc.perform(get("/api/v1/ingredients/"+id)).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("Inventory database unavailable"));
    }
    @Test void patchRejectsExplicitNull() throws Exception {
        mvc.perform(patch("/api/v1/ingredients/"+id).header("If-Match","\"old\"").contentType(MediaType.APPLICATION_JSON).content("{\"name\":null}"))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
