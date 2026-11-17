package com.bf.inventory.production;

import com.bf.inventory.repository.*;
import com.bf.inventory.security.InventoryIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

@SpringBootTest(properties={"spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "spring.flyway.enabled=false","inventory.internal-secret=test-production-gateway","inventory.recipe-secret=test-production-read",
        "ORDER_INVENTORY_SECRET=test-order-writer"})
class ProductionSecurityTest {
    @Autowired WebApplicationContext context;
    @MockitoBean InventoryRepository repository;
    @MockitoBean StockQueryRepository stocks;
    @MockitoBean PurchaseRepository purchases;
    @MockitoBean ProductionService service;
    @MockitoBean ProductionRecipeClient recipes;
    MockMvc mvc;ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    UUID tenant=UUID.randomUUID(),branch=UUID.randomUUID(),user=UUID.randomUUID();
    @BeforeEach void setup(){mvc=MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();}
    @Test void gatewayAndRecipeCredentialsCannotImpersonateOrder()throws Exception{
        for(String secret:List.of("test-production-gateway","test-production-read","wrong-test-secret"))
            mvc.perform(post("/internal/inventory/consumptions").header("X-Internal-Secret",secret).header("X-Tenant-Id",tenant)
                    .header("X-Branch-Id",branch).header("X-User-Id",user).header("X-User-Role","ORDER")
                    .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service,recipes);
    }
    @Test void orderCredentialIsRestrictedToConsumptionAndCannotPostProduction()throws Exception{
        mvc.perform(post("/api/v1/inventory/production-batches").header("X-Internal-Secret","test-order-writer")
                .header("X-Tenant-Id",tenant).header("X-Branch-Id",branch).header("X-User-Id",user)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service,recipes);
    }
    @Test void trustedOrderPostsAuthoritativeSnapshotAndPaidIsNotAConsumptionTrigger()throws Exception{
        var input=new ProductionModels.Consumption(UUID.randomUUID(),UUID.randomUUID(),BigDecimal.ONE,Instant.now(),List.of(),ProductionModels.Trigger.DONE);
        var snapshot=new ProductionModels.ConsumptionSnapshot("{\"version\":1}",List.of());
        when(recipes.consumption(any(),any())).thenReturn(snapshot);
        when(service.consume(any(),any(),any())).thenReturn(new ProductionModels.Document(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"SALE",Instant.now(),"{}",BigDecimal.ZERO,List.of()));
        String body=json.writeValueAsString(input);
        mvc.perform(post("/internal/inventory/consumptions").header("X-Internal-Secret","test-order-writer").header("X-Tenant-Id",tenant)
                .header("X-Branch-Id",branch).header("X-User-Id",user).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        verify(service).consume(argThat(w->w.role().equals("ORDER")&&w.tenantId().equals(tenant)&&w.branchId().equals(branch)),eq(input),eq(snapshot));
        mvc.perform(post("/internal/inventory/consumptions").header("X-Internal-Secret","test-order-writer").header("X-Tenant-Id",tenant)
                .header("X-Branch-Id",branch).header("X-User-Id",user).contentType(MediaType.APPLICATION_JSON).content(body.replace("DONE","PAID"))).andExpect(status().isBadRequest());
    }
    @Test void quantityPolicyHttpDeniesUnauthorizedRolesAndForgedApproverFields()throws Exception{
        String root="/api/v1/inventory/consumption-policies";
        String body="{\"ingredientId\":\""+UUID.randomUUID()+"\",\"stockUnit\":\"g\",\"quantum\":{\"numerator\":\"1\",\"denominator\":\"1000\"},\"roundingMode\":\"HALF_UP\",\"usageRule\":\"DIVISIBLE\",\"effectiveFrom\":\"2035-01-01T00:00:00Z\",\"reason\":\"Explicit fixture\"}";
        mvc.perform(post(root).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        for(String role:List.of("CASHIER","WAITER","KITCHEN","STOREKEEPER"))
            mvc.perform(post(root).header("X-Internal-Secret","test-production-gateway").header("X-Tenant-Id",tenant).header("X-Branch-Id",branch)
                    .header("X-User-Id",user).header("X-User-Role",role).header("Idempotency-Key","denied")
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        String approval="{\"contentHash\":\""+"0".repeat(64)+"\",\"reason\":\"No delegation\"}";
        mvc.perform(post(root+"/"+UUID.randomUUID()+"/approvals").header("X-Internal-Secret","test-production-gateway").header("X-Tenant-Id",tenant).header("X-Branch-Id",branch)
                .header("X-User-Id",user).header("X-User-Role","MANAGER").header("If-Match","\"1\"").header("Idempotency-Key","denied")
                .contentType(MediaType.APPLICATION_JSON).content(approval)).andExpect(status().isForbidden());
        mvc.perform(post(root+"/"+UUID.randomUUID()+"/approvals").header("X-Internal-Secret","test-production-gateway").header("X-Tenant-Id",tenant).header("X-Branch-Id",branch)
                .header("X-User-Id",user).header("X-User-Role","OWNER").header("If-Match","\"1\"").header("Idempotency-Key","forged")
                .contentType(MediaType.APPLICATION_JSON).content(approval.substring(0,approval.length()-1)+",\"approvedBy\":\""+user+"\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(repository);
    }
    @Test void storekeeperCannotStartProductionOrCallRecipeTransport()throws Exception{
        mvc.perform(post("/api/v1/inventory/production-batches").header("X-Internal-Secret","test-production-gateway").header("X-Tenant-Id",tenant)
                .header("X-Branch-Id",branch).header("X-User-Id",user).header("X-User-Role","STOREKEEPER")
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new ProductionModels.DraftInput(UUID.randomUUID(),UUID.randomUUID(),BigDecimal.ONE))))
                .andExpect(status().isForbidden());verifyNoInteractions(service,recipes);
    }
}
