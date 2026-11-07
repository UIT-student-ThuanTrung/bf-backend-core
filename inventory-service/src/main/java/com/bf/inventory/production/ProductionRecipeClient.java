package com.bf.inventory.production;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.api.InventoryException;
import com.bf.inventory.security.InventoryIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.client.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import java.math.*;
import java.util.*;
import static com.bf.inventory.production.ProductionModels.*;

@org.springframework.stereotype.Component
public class ProductionRecipeClient {
    private final RestClient client; private final String secret;
    private final ObjectMapper mapper=new ObjectMapper().findAndRegisterModules()
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,false);
    @org.springframework.beans.factory.annotation.Autowired
    public ProductionRecipeClient(@Value("${services.recipe.url:http://localhost:8084}") String url,
            @Value("${INVENTORY_RECIPE_SECRET:}") String secret) {
        this.secret=secret;
        var factory=new SimpleClientHttpRequestFactory(); factory.setConnectTimeout(2000);factory.setReadTimeout(3000);
        client=RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }
    ProductionRecipeClient(RestClient client,String secret){this.client=client;this.secret=secret;}
    public record Recipe(UUID recipeId,String ownerType,UUID ownerId,int version,String status,BigDecimal outputQuantity,String outputUnit,List<Item> lines,java.time.Instant effectiveFrom) {}
    public record Item(UUID ingredientId,BigDecimal quantity,String unit,BigDecimal wastePct,String stockUnit,BigDecimal conversionFactor) {}
    public record Deduction(UUID ingredientId,BigDecimal totalStockDeduction,String stockUnit) {}
    public record Preview(List<Deduction> deductions,List<Object> warnings,List<Object> recipes) {}
    public RecipeSnapshot production(InventoryIdentity who,UUID id) {
        requireSecret();
        try {
            var body=client.get().uri("/internal/recipes/production/{id}",id).header("X-Internal-Secret",secret)
                    .header("X-Tenant-Id",who.tenantId().toString()).retrieve().body(String.class);
            var result=mapper.readValue(body,new com.fasterxml.jackson.core.type.TypeReference<ApiResponse<Recipe>>(){});
            if(result==null||!result.success()||result.data()==null)throw unavailable();
            var r=result.data();
            if(!id.equals(r.recipeId())||r.version()<1||!"INGREDIENT".equals(r.ownerType())||!"ACTIVE".equals(r.status())||r.ownerId()==null
                    ||r.outputQuantity()==null||r.outputQuantity().signum()<=0||r.outputUnit()==null||r.lines()==null||r.lines().isEmpty()||r.effectiveFrom()==null)throw unavailable();
            var items=new ArrayList<Component>();
            for(var l:r.lines()) {
                if(l.ingredientId()==null||l.quantity()==null||l.quantity().signum()<=0||l.wastePct()==null||l.wastePct().signum()<0
                        ||l.wastePct().compareTo(new BigDecimal("100"))>0||l.conversionFactor()==null||l.conversionFactor().signum()<=0||l.stockUnit()==null)throw unavailable();
                items.add(new Component(l.ingredientId(),l.quantity().multiply(BigDecimal.ONE.add(l.wastePct().movePointLeft(2)))
                        .divide(l.conversionFactor(),8,RoundingMode.HALF_UP),l.stockUnit()));
            }
            return new RecipeSnapshot(id,r.ownerId(),r.version(),r.outputQuantity(),r.outputUnit(),items,r.effectiveFrom());
        } catch(HttpClientErrorException.NotFound e) { throw new InventoryException(404,"Production recipe not found"); }
        catch(InventoryException e){throw e;}
        catch(Exception e) { var failure=unavailable();failure.initCause(e);throw failure; }
    }
    public ConsumptionSnapshot consumption(InventoryIdentity who,Consumption request) {
        requireSecret();
        try {
            var body=client.get().uri(b->{var u=b.path("/internal/recipes/consumption/{id}").queryParam("quantity",request.quantity())
                    .queryParam("at",request.occurredAt()); if(!request.optionItemIds().isEmpty())u.queryParam("optionItemIds",request.optionItemIds());return u.build(request.variantId());})
                    .header("X-Internal-Secret",secret).header("X-Tenant-Id",who.tenantId().toString()).retrieve()
                    .body(String.class);
            var result=mapper.readValue(body,new com.fasterxml.jackson.core.type.TypeReference<ApiResponse<Preview>>(){});
            if(result==null||!result.success()||result.data()==null||result.data().deductions()==null||result.data().warnings()==null||result.data().recipes()==null)throw unavailable();
            if(!result.data().warnings().isEmpty())throw new InventoryException(409,"Incomplete recipe; consumption must remain pending, no partial stock posting");
            if(result.data().recipes().isEmpty())throw unavailable();
            var data=result.data();
            var components=data.deductions().stream().map(d->{if(d.ingredientId()==null||d.totalStockDeduction()==null||d.totalStockDeduction().signum()<0||d.stockUnit()==null)throw unavailable();
                return new Component(d.ingredientId(),d.totalStockDeduction(),d.stockUnit());}).toList();
            if(components.stream().map(Component::ingredientId).distinct().count()!=components.size())throw unavailable();
            return new ConsumptionSnapshot(new ObjectMapper().findAndRegisterModules().writeValueAsString(data),components);
        } catch(InventoryException e){throw e;}catch(Exception e){var failure=unavailable();failure.initCause(e);throw failure;}
    }
    private void requireSecret(){if(secret.isBlank())throw new InventoryException(503,"INVENTORY_RECIPE_SECRET is required for Recipe transport");}
    private InventoryException unavailable(){return new InventoryException(503,"Recipe unavailable or invalid snapshot");}
}
