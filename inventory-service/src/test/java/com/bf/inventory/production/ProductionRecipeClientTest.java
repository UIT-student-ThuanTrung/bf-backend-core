package com.bf.inventory.production;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import com.bf.inventory.api.InventoryException;
import com.bf.inventory.security.InventoryIdentity;
import java.util.*;
import java.math.BigDecimal;
import java.time.Instant;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class ProductionRecipeClientTest {
    final UUID tenant=UUID.randomUUID(),recipe=UUID.randomUUID(),output=UUID.randomUUID(),raw=UUID.randomUUID();
    final InventoryIdentity who=new InventoryIdentity(tenant,UUID.randomUUID(),UUID.randomUUID(),"OWNER");
    @Test void verifiesRecipeIdentityYieldAndConvertsPlannedInputs(){
        var builder=RestClient.builder().baseUrl("http://recipe");var server=MockRestServiceServer.bindTo(builder).build();
        var client=new ProductionRecipeClient(builder.build(),"test-production-reader-only");
        server.expect(requestTo("http://recipe/internal/recipes/production/"+recipe)).andExpect(header("X-Tenant-Id",tenant.toString()))
                .andExpect(header("X-Internal-Secret","test-production-reader-only")).andRespond(withSuccess("""
                {"success":true,"data":{"recipeId":"%s","ownerType":"INGREDIENT","ownerId":"%s","version":2,"status":"ACTIVE",
                "outputQuantity":1000,"outputUnit":"ml","effectiveFrom":"2026-01-01T00:00:00Z","lines":[{"ingredientId":"%s","quantity":100,"unit":"g","wastePct":10,"stockUnit":"kg","conversionFactor":1000}]}}
                """.formatted(recipe,output,raw),MediaType.APPLICATION_JSON));
        var snapshot=client.production(who,recipe);assertThat(snapshot.components().getFirst().quantity()).isEqualByComparingTo("0.11");assertThat(snapshot.version()).isEqualTo(2);server.verify();
    }
    @Test void rejectsIncompleteConsumptionInsteadOfPostingPartialStock(){
        var builder=RestClient.builder().baseUrl("http://recipe");var server=MockRestServiceServer.bindTo(builder).build();var client=new ProductionRecipeClient(builder.build(),"test-only");
        server.expect(anything()).andRespond(withSuccess("{\"success\":true,\"data\":{\"recipes\":[],\"deductions\":[],\"warnings\":[{\"message\":\"missing\"}]}}",MediaType.APPLICATION_JSON));
        var request=new ProductionModels.Consumption(UUID.randomUUID(),UUID.randomUUID(),BigDecimal.ONE,Instant.now(),List.of(),ProductionModels.Trigger.DONE);
        assertThatThrownBy(()->client.consumption(who,request)).isInstanceOfSatisfying(InventoryException.class,e->assertThat(e.status()).isEqualTo(409));server.verify();
    }
    @Test void missingCredentialsAndInvalidRecipesFailClosed(){
        var builder=RestClient.builder().baseUrl("http://recipe");var server=MockRestServiceServer.bindTo(builder).build();
        assertThatThrownBy(()->new ProductionRecipeClient(builder.build(),"").production(who,recipe)).isInstanceOfSatisfying(InventoryException.class,e->assertThat(e.status()).isEqualTo(503));
        server.expect(anything()).andRespond(withSuccess("{\"success\":true,\"data\":null}",MediaType.APPLICATION_JSON));
        assertThatThrownBy(()->new ProductionRecipeClient(builder.build(),"test-only").production(who,recipe)).isInstanceOf(InventoryException.class);server.verify();
    }
}
