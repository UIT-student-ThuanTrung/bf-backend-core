package com.bf.inventory.service;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryModels.*;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class InventoryServiceTest {
    InventoryRepository repo; JdbcTemplate jdbc; InventoryService service;
    UUID tenant=UUID.randomUUID(),branch=UUID.randomUUID(),id=UUID.randomUUID(),key=UUID.randomUUID();
    InventoryIdentity owner=new InventoryIdentity(tenant,branch,UUID.randomUUID(),"OWNER");
    Ingredient ingredient(boolean active,long version) { return new Ingredient(id,tenant,"TEA","Tea","RAW","g",null,null,new BigDecimal("10"),BigDecimal.ZERO,active,version,List.of()); }
    @BeforeEach void setup() { repo=mock(InventoryRepository.class);jdbc=mock(JdbcTemplate.class);when(repo.jdbc()).thenReturn(jdbc);service=new InventoryService(repo); }
    @Test void weightedAverageUsesQuantityAndRoundsOnce() {
        assertThat(InventoryService.weightedCost(new BigDecimal("10"),new BigDecimal("5"),new BigDecimal("20"),new BigDecimal("10"))).isEqualByComparingTo("8.33");
        assertThat(InventoryService.weightedCost(BigDecimal.ZERO,BigDecimal.ZERO,new BigDecimal("2"),new BigDecimal("12.50"))).isEqualByComparingTo("12.50");
    }
    @Test void storekeeperCannotWrite() {
        var who=new InventoryIdentity(tenant,branch,UUID.randomUUID(),"STOREKEEPER");
        assertThatThrownBy(()->service.create(who,null)).isInstanceOf(InventoryException.class).extracting(e->((InventoryException)e).status()).isEqualTo(403);
        verifyNoInteractions(repo);
    }
    @Test void missingBranchCannotWriteOpening() {
        var who=new InventoryIdentity(tenant,null,UUID.randomUUID(),"OWNER");
        assertThatThrownBy(()->service.opening(who,id,new Opening(key,BigDecimal.ONE,BigDecimal.ONE))).isInstanceOf(InventoryException.class).hasMessageContaining("branch");
        verify(repo,never()).jdbc();
    }
    @Test void stalePatchCannotOverwrite() {
        when(repo.get(tenant,id,true)).thenReturn(ingredient(true,2));
        assertThatThrownBy(()->service.patch(owner,id,"\"old\"",new PatchIngredient("New",null,null,false))).isInstanceOf(InventoryException.class).extracting(e->((InventoryException)e).status()).isEqualTo(412);
        verifyNoInteractions(jdbc);
    }
    @Test void patchRequiresPrecondition() {
        when(repo.get(tenant,id,true)).thenReturn(ingredient(true,2));
        assertThatThrownBy(()->service.patch(owner,id,null,new PatchIngredient(null,null,false,false))).isInstanceOf(InventoryException.class).extracting(e->((InventoryException)e).status()).isEqualTo(428);
    }
    @Test void duplicateNameRequiresAcknowledgement() {
        when(repo.duplicateName(eq(tenant),eq("Tea"),any())).thenReturn(true);
        var request=new CreateIngredient("TEA","Tea","g",null,null,BigDecimal.ZERO,List.of(),false);
        assertThatThrownBy(()->service.create(owner,request)).isInstanceOf(InventoryException.class).hasMessageContaining("allowDuplicateName");
        verifyNoInteractions(jdbc);
    }
    @Test void repeatedOpeningReturnsOriginalReceiptWithoutWriting() {
        var receipt=new Receipt(UUID.randomUUID(),id,tenant,branch,key,new BigDecimal("2.000"),new BigDecimal("5.00"));
        when(repo.receipt(tenant,branch,key)).thenReturn(List.of(receipt));
        assertThat(service.opening(owner,id,new Opening(key,new BigDecimal("2"),new BigDecimal("5")))).isEqualTo(receipt);
        verify(jdbc,never()).update(anyString(),any(Object[].class));
        verify(repo,never()).get(any(),any(),anyBoolean());
    }
    @Test void repeatedKeyWithChangedContentConflicts() {
        when(repo.receipt(tenant,branch,key)).thenReturn(List.of(new Receipt(UUID.randomUUID(),id,tenant,branch,key,BigDecimal.ONE,BigDecimal.ONE)));
        assertThatThrownBy(()->service.opening(owner,id,new Opening(key,BigDecimal.TEN,BigDecimal.ONE))).isInstanceOf(InventoryException.class).hasMessageContaining("different content");
    }
    @Test void hiddenIngredientCannotReceiveNewOpeningStock() {
        when(repo.receipt(tenant,branch,key)).thenReturn(List.of());when(repo.get(tenant,id,true)).thenReturn(ingredient(false,0));
        assertThatThrownBy(()->service.opening(owner,id,new Opening(key,BigDecimal.ONE,BigDecimal.ONE))).isInstanceOf(InventoryException.class).hasMessageContaining("Inactive");
    }
    @Test void duplicateConversionUnitsAreRejectedIgnoringCase() {
        var request=new CreateIngredient("TEA","Tea","g",null,null,BigDecimal.ZERO,List.of(new Unit("kg",BigDecimal.TEN),new Unit("KG",BigDecimal.ONE)),false);
        assertThatThrownBy(()->service.create(owner,request)).isInstanceOf(InventoryException.class).hasMessageContaining("Duplicate conversion");
    }
    @Test void recipeCannotEnumerateCatalog() {
        assertThatThrownBy(()->service.list(new InventoryIdentity(tenant,null,null,"RECIPE"),"",null,0,20)).isInstanceOf(InventoryException.class).hasMessageContaining("details");
    }
    @Test void invalidPaginationIsRejected() {
        assertThatThrownBy(()->service.list(owner,"",null,0,101)).isInstanceOf(InventoryException.class);
    }
}
