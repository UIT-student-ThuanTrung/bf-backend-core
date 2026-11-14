package com.bf.inventory.service;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryModels.Page;
import com.bf.inventory.api.StockQueryModels.Balance;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.repository.StockQueryRepository;
import com.bf.inventory.security.InventoryIdentity;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StockQueryServiceTest {
    InventoryRepository inventory;StockQueryRepository queries;StockQueryService service;
    InventoryIdentity owner=new InventoryIdentity(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"OWNER");
    @BeforeEach void setup() { inventory=mock(InventoryRepository.class);queries=mock(StockQueryRepository.class);service=new StockQueryService(inventory,queries,2); }
    @Test void requiresVerifiedBranchAndStockRole() {
        for(var who:List.of(new InventoryIdentity(owner.tenantId(),null,owner.userId(),"OWNER"),new InventoryIdentity(owner.tenantId(),owner.branchId(),null,"RECIPE"),new InventoryIdentity(owner.tenantId(),owner.branchId(),owner.userId(),"CASHIER"))) {
            assertThatThrownBy(()->service.balances(who,"",null,null,0,20)).isInstanceOf(InventoryException.class);
        }
        verifyNoInteractions(inventory,queries);
    }
    @Test void validatesRangeReasonAndPaginationBeforeReading() {
        var id=UUID.randomUUID();var now=Instant.now();
        assertThatThrownBy(()->service.movements(owner,id,null,now,now,0,20)).hasMessageContaining("earlier");
        assertThatThrownBy(()->service.movements(owner,id,"UNKNOWN",null,null,0,20)).hasMessageContaining("Unknown");
        assertThatThrownBy(()->service.balances(owner,"",null,null,-1,20)).hasMessageContaining("pagination");
        verifyNoInteractions(queries);
    }
    @Test void exportRejectsOversizeRatherThanReturningFirstPage() {
        when(queries.balances(owner.tenantId(),owner.branchId(),"",null,null,0,2)).thenReturn(new Page<Balance>(List.of(),0,2,3,2));
        assertThatThrownBy(()->service.exportBalances(owner,"",null,null)).hasMessageContaining("narrow the filters");
    }
    @Test void exportIncludesAllMatchingRowsAndExactTextIdentifiers() throws Exception {
        var b=new Balance(UUID.randomUUID(),owner.tenantId(),owner.branchId(),"TEA","=HYPERLINK(\"bad\")","g",BigDecimal.ONE,BigDecimal.TEN,BigDecimal.ZERO,BigDecimal.TEN,false,true);
        when(queries.balances(owner.tenantId(),owner.branchId(),"TEA",true,null,0,2)).thenReturn(new Page<>(List.of(b,b),0,2,2,1));
        var data=service.exportBalances(owner,"TEA",true,null);
        assertThat(data[0]).isEqualTo((byte)'P');assertThat(data[1]).isEqualTo((byte)'K');
        java.nio.file.Files.createDirectories(java.nio.file.Path.of("build/test-workbooks"));
        java.nio.file.Files.write(java.nio.file.Path.of("build/test-workbooks/stock-balances.xlsx"),data);
        verify(queries).balances(owner.tenantId(),owner.branchId(),"TEA",true,null,0,2);
    }
}
