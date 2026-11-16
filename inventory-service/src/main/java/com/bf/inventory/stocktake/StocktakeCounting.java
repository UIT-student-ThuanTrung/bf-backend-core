package com.bf.inventory.stocktake;

import com.bf.inventory.api.InventoryException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import static com.bf.inventory.stocktake.StocktakeModels.*;

/** Physical normalization is explicit evidence, never inferred from ledger time. */
public final class StocktakeCounting {
    private StocktakeCounting() {}
    public static BigDecimal normalize(List<CountPart> parts,Map<String,BigDecimal> snapshotUnits,Instant snapshotAt) {
        if(parts==null)throw invalid("Count parts required");
        if(parts.isEmpty())return null;
        var locations=new HashSet<String>();BigDecimal total=BigDecimal.ZERO;
        for(var part:parts){
            if(part==null||part.locationKey()==null||part.locationKey().isBlank()||!locations.add(part.locationKey().trim().toLowerCase(Locale.ROOT)))
                throw invalid("Each physical location must occur exactly once");
            if(part.observedAt()==null||part.observedAt().isBefore(snapshotAt)||part.observedAt().isAfter(Instant.now())
                    ||part.reconciliationReference()==null||part.reconciliationReference().isBlank())
                throw invalid("Observation time and reconciliation evidence required");
            if(part.quantity()==null||part.quantity().signum()<0||part.netPhysicalChange()==null||part.unitName()==null)
                throw invalid("Observed quantity, unit and confirmed physical change required");
            var factor=snapshotUnits.get(part.unitName().trim().toLowerCase(Locale.ROOT));
            if(factor==null)throw invalid("Unit was not present in the snapshot");
            var normalized=quantity(part.quantity().multiply(factor).subtract(part.netPhysicalChange()));
            if(normalized.signum()<0)throw invalid("Normalized count cannot be negative");
            total=quantity(total.add(normalized));
        }
        return total;
    }
    public static BigDecimal quantity(BigDecimal value){
        try{var q=value.setScale(3,RoundingMode.UNNECESSARY);if(q.precision()>12)throw invalid("Quantity overflow");return q;}
        catch(ArithmeticException e){throw invalid("Quantity requires at most three decimals");}
    }
    private static InventoryException invalid(String message){return new InventoryException(400,"COUNT_RECONCILIATION_REQUIRED",message);}
}
