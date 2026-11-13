package com.bf.inventory.stocktake;

import com.bf.inventory.api.InventoryException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.bf.inventory.stocktake.StocktakeModels.*;

class StocktakeCountingTest {
    final Instant snapshot=Instant.now().minusSeconds(60);
    final Map<String,BigDecimal> units=Map.of("g",BigDecimal.ONE,"kg",new BigDecimal("1000"));
    CountPart part(String location,String amount,String unit,String change){return new CountPart(location,new BigDecimal(amount),unit,Instant.now().minusSeconds(1),new BigDecimal(change),"physical-reconciliation-123");}
    @Test void preservesOperationsAfterSnapshotInsteadOfReplacingCurrentBalance(){
        var counted=StocktakeCounting.normalize(List.of(part("shelf","102","g","7")),units,snapshot);
        assertThat(counted).isEqualByComparingTo("95");
        var difference=counted.subtract(new BigDecimal("100"));
        assertThat(new BigDecimal("107").add(difference)).isEqualByComparingTo("102");
    }
    @Test void countsDisjointLocationsAndConvertsFromSnapshotUnits(){
        assertThat(StocktakeCounting.normalize(List.of(part("shelf","1","kg","0"),part("fridge","500","g","0")),units,snapshot)).isEqualByComparingTo("1500");
    }
    @Test void repeatedLocationCannotBeAddedTwice(){
        assertThatThrownBy(()->StocktakeCounting.normalize(List.of(part("shelf","1","kg","0"),part(" SHELF ","1","kg","0")),units,snapshot)).isInstanceOf(InventoryException.class);
    }
    @Test void uncountedIsNullAndExplicitZeroIsARealCount(){
        assertThat(StocktakeCounting.normalize(List.of(),units,snapshot)).isNull();
        assertThat(StocktakeCounting.normalize(List.of(part("shelf","0","g","0")),units,snapshot)).isEqualByComparingTo("0");
    }
    @Test void physicalEvidenceIsRequiredEvenWhenNoChangesAreDeclared(){
        var p=new CountPart("shelf",BigDecimal.ONE,"g",Instant.now().minusSeconds(1),BigDecimal.ZERO,"");
        assertThatThrownBy(()->StocktakeCounting.normalize(List.of(p),units,snapshot)).isInstanceOfSatisfying(InventoryException.class,e->assertThat(e.errorCode()).isEqualTo("COUNT_RECONCILIATION_REQUIRED"));
    }
    @Test void rejectsUnknownUnitsNegativeNormalizedCountsAndOverflow(){
        for(var p:List.of(part("shelf","1","bag","0"),part("shelf","1","g","2"),part("shelf","999999999","kg","0")))
            assertThatThrownBy(()->StocktakeCounting.normalize(List.of(p),units,snapshot)).isInstanceOf(InventoryException.class);
    }
    @Test void refusesRoundingPhysicalQuantitiesAndObservationsBeforeSnapshot(){
        assertThatThrownBy(()->StocktakeCounting.normalize(List.of(part("shelf","0.0001","g","0")),units,snapshot)).isInstanceOf(InventoryException.class);
        var p=new CountPart("shelf",BigDecimal.ONE,"g",snapshot.minusSeconds(1),BigDecimal.ZERO,"reconciled");
        assertThatThrownBy(()->StocktakeCounting.normalize(List.of(p),units,snapshot)).isInstanceOf(InventoryException.class);
    }
}
