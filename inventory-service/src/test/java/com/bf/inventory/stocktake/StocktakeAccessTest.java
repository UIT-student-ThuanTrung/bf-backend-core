package com.bf.inventory.stocktake;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StocktakeAccessTest {
    @Test void blankScopeDefaultsNeverEnableStocktakeAndMalformedCertificationFailsStartup(){
        var repo=mock(InventoryRepository.class);
        assertThatCode(()->new StocktakeService(repo,"","")).doesNotThrowAnyException();
        assertThatThrownBy(()->new StocktakeService(repo,UUID.randomUUID()+"/"+UUID.randomUUID(),"")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new StocktakeService(repo,"not-a-scope","evidence")).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(repo);
    }
    @Test void readCredentialsAndMissingBranchCannotEnterStocktakeRepository(){
        var repo=mock(InventoryRepository.class);var service=new StocktakeService(repo,"","");
        for(var role:new String[]{"RECIPE","ORDER","CASHIER","KITCHEN"}){
            var who=new InventoryIdentity(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),role);
            assertThatThrownBy(()->service.get(who,UUID.randomUUID())).isInstanceOf(InventoryException.class);
        }
        var who=new InventoryIdentity(UUID.randomUUID(),null,UUID.randomUUID(),"OWNER");
        assertThatThrownBy(()->service.get(who,UUID.randomUUID())).isInstanceOf(InventoryException.class);
        verifyNoInteractions(repo);
    }
}
