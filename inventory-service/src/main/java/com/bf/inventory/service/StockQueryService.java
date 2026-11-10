package com.bf.inventory.service;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryModels.Page;
import com.bf.inventory.api.StockQueryModels.*;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.repository.StockQueryRepository;
import com.bf.inventory.security.InventoryIdentity;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class StockQueryService {
    private final InventoryRepository inventory;
    private final StockQueryRepository queries;
    private final int exportLimit;
    public StockQueryService(InventoryRepository inventory,StockQueryRepository queries,
            @Value("${inventory.export.max-rows:10000}") int exportLimit) {
        if(exportLimit<1 || exportLimit>100000)throw new IllegalArgumentException("Export limit must be between 1 and 100000");
        this.inventory=inventory;this.queries=queries;this.exportLimit=exportLimit;
    }
    private void scope(InventoryIdentity who) {
        if(who==null)throw new InventoryException(401,"Identity required");
        if(!Set.of("OWNER","MANAGER","STOREKEEPER").contains(who.role()) || who.branchId()==null)
            throw new InventoryException(403,"Stock read permission and verified branch required");
        inventory.scope(who);
    }
    private void pagination(int page,int size) {
        if(page<0||size<1||size>100)throw new InventoryException(400,"Invalid pagination");
    }
    private void search(String q) {
        if(q==null||q.length()>120)throw new InventoryException(400,"Search exceeds 120 characters");
    }
    private void range(String reason,Instant from,Instant to) {
        if(from!=null&&to!=null&&!from.isBefore(to))throw new InventoryException(400,"from must be earlier than to");
        if(reason!=null&&!Set.of("SALE","RECEIPT","RECEIPT_VOID","WASTE","STOCKTAKE_ADJUST","TRANSFER_OUT","TRANSFER_IN","REFUND_RESTOCK","PRODUCTION","PRODUCTION_VOID").contains(reason))
            throw new InventoryException(400,"Unknown stock movement reason");
    }
    public Page<Balance> balances(InventoryIdentity who,String q,Boolean active,Boolean below,int page,int size) {
        scope(who);search(q);pagination(page,size);
        return queries.balances(who.tenantId(),who.branchId(),q,active,below,page,size);
    }
    public Balance balance(InventoryIdentity who,UUID id) {
        scope(who);return queries.balance(who.tenantId(),who.branchId(),id);
    }
    public Page<Movement> movements(InventoryIdentity who,UUID id,String reason,Instant from,Instant to,int page,int size) {
        scope(who);pagination(page,size);range(reason,from,to);
        inventory.get(who.tenantId(),id,false);
        return queries.movements(who.tenantId(),who.branchId(),id,reason,from,to,page,size);
    }
    public byte[] exportBalances(InventoryIdentity who,String q,Boolean active,Boolean below) {
        scope(who);search(q);
        var data=queries.balances(who.tenantId(),who.branchId(),q,active,below,0,exportLimit);
        checkLimit(data.totalElements());
        return StockWorkbook.write(List.of("ingredientId","branchId","ingredientCode","name","baseUnit","quantity","avgCost (VND/baseUnit)","minStock","stockValue (VND)","belowMin","isActive"),
            data.content().stream().map(b->java.util.Arrays.<Object>asList(b.ingredientId(),b.branchId(),b.ingredientCode(),b.name(),b.baseUnit(),b.quantity(),b.avgCost(),b.minStock(),b.stockValue(),b.belowMin(),b.isActive())).toList());
    }
    public byte[] exportMovements(InventoryIdentity who,UUID id,String reason,Instant from,Instant to) {
        scope(who);range(reason,from,to);inventory.get(who.tenantId(),id,false);
        var data=queries.movements(who.tenantId(),who.branchId(),id,reason,from,to,0,exportLimit);
        checkLimit(data.totalElements());
        return StockWorkbook.write(List.of("movementId","branchId","ingredientId","qtyChange","balanceAfter","reason","refType","refId","costAtMoment (VND/baseUnit)","createdAt (UTC)","createdBy","effectiveCostAtMoment (VND/baseUnit)","valuationAdjustment (VND)"),
            data.content().stream().map(m->java.util.Arrays.<Object>asList(m.movementId(),m.branchId(),m.ingredientId(),m.qtyChange(),m.balanceAfter(),m.reason(),m.refType(),m.refId(),m.costAtMoment(),m.createdAt(),m.createdBy(),m.effectiveCostAtMoment(),m.valuationAdjustment())).toList());
    }
    private void checkLimit(long rows) {
        if(rows>exportLimit)throw new InventoryException(400,"Export exceeds "+exportLimit+" rows; narrow the filters");
    }
}
