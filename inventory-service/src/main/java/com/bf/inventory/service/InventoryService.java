package com.bf.inventory.service;

import com.bf.inventory.api.InventoryModels.*;
import com.bf.inventory.api.InventoryException;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashSet;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class InventoryService {
    private final InventoryRepository repo;
    public InventoryService(InventoryRepository repo) { this.repo=repo; }
    private void scope(InventoryIdentity who,boolean write) {
        if(who==null) throw new InventoryException(401,"Identity required");
        if(write && !"OWNER".equals(who.role()) && !"MANAGER".equals(who.role())) throw new InventoryException(403,"Write permission required");
        if(!write && !java.util.Set.of("OWNER","MANAGER","STOREKEEPER","RECIPE").contains(who.role())) throw new InventoryException(403,"Read permission required");
        repo.scope(who);
    }
    public Ingredient get(InventoryIdentity who,UUID id) { scope(who,false); return repo.get(who.tenantId(),id,false); }
    public Page<Ingredient> list(InventoryIdentity who,String q,Boolean active,int page,int size) {
        scope(who,false);
        if("RECIPE".equals(who.role())) throw new InventoryException(403,"Recipe may only read ingredient details");
        if(page<0 || size<1 || size>100 || q.length()>120) throw new InventoryException(400,"Invalid pagination or search");
        return repo.list(who.tenantId(),q,active,page,size);
    }
    public Ingredient create(InventoryIdentity who,CreateIngredient request) {
        scope(who,true); UUID id=UUID.randomUUID(); String name=request.name().trim();
        String kind=request.kind()==null?"RAW":request.kind();
        if(("SEMI_FINISHED".equals(kind) && request.shelfLifeMinutes()==null) || ("RAW".equals(kind)&&request.shelfLifeMinutes()!=null))
            throw new InventoryException(400,"Semi-finished ingredients require shelfLifeMinutes; RAW must not set it");
        if(name.isBlank()) throw new InventoryException(400,"Name is required");
        warnName(who.tenantId(),name,id,request.allowDuplicateName());
        var names=new HashSet<String>();
        for(var u:request.units()) {
            if(!names.add(u.unitName().trim().toLowerCase(Locale.ROOT))) throw new InventoryException(400,"Duplicate conversion unit");
            if(u.unitName().trim().equalsIgnoreCase(request.baseUnit().trim()) && u.factorToBase().compareTo(BigDecimal.ONE)!=0) throw new InventoryException(400,"Base unit factor must be one");
        }
        repo.jdbc().update("insert into ingredients(ingredient_id,tenant_id,ingredient_code,name,base_unit,group_name,default_supplier_id,min_stock,kind,shelf_life_minutes) values (?,?,?,?,?,?,?,?,?,?)",
            id,who.tenantId(),request.ingredientCode().toUpperCase(Locale.ROOT),name,request.baseUnit().trim(),request.groupName(),request.defaultSupplierId(),request.minStock(),kind,request.shelfLifeMinutes());
        for(var u:request.units()) repo.jdbc().update("insert into ingredient_units(tenant_id,ingredient_id,unit_name,factor_to_base) values (?,?,?,?)",who.tenantId(),id,u.unitName().trim(),u.factorToBase());
        return repo.get(who.tenantId(),id,false);
    }
    private void warnName(UUID tenant,String name,UUID id,boolean accepted) {
        repo.lockName(tenant,name);
        if(!accepted && repo.duplicateName(tenant,name,id)) throw new InventoryException(409,"Duplicate name warning; resubmit with allowDuplicateName=true to continue");
    }
    public Ingredient patch(InventoryIdentity who,UUID id,String match,PatchIngredient request) {
        scope(who,true); var old=repo.get(who.tenantId(),id,true);
        if(match==null) throw new InventoryException(428,"If-Match required");
        if(!etag(old).equals(match)) throw new InventoryException(412,"Ingredient changed; reload before editing");
        String name=request.name()==null?old.name():request.name().trim();
        if(request.shelfLifeMinutes()!=null&&!old.kind().equals("SEMI_FINISHED"))throw new InventoryException(400,"Shelf life is configured only for semi-finished ingredients");
        if(name.isBlank()) throw new InventoryException(400,"Name is required");
        warnName(who.tenantId(),name,id,request.allowDuplicateName());
        repo.jdbc().update("update ingredients set name=?,min_stock=?,is_active=?,shelf_life_minutes=?,version=version+1 where tenant_id=? and ingredient_id=?",
            name,request.minStock()==null?old.minStock():request.minStock(),request.isActive()==null?old.isActive():request.isActive(),request.shelfLifeMinutes()==null?old.shelfLifeMinutes():request.shelfLifeMinutes(),who.tenantId(),id);
        return repo.get(who.tenantId(),id,false);
    }
    public Receipt opening(InventoryIdentity who,UUID id,Opening request) {
        scope(who,true);
        if(who.branchId()==null) throw new InventoryException(403,"Verified branch context required");
        repo.lockBranch(who);
        // Serialize a key even if two concurrent requests target different ingredients.
        repo.jdbc().queryForObject("select pg_advisory_xact_lock(hashtextextended(?,0))",Object.class,who.tenantId()+":"+who.branchId()+":"+request.confirmKey());
        var prior=repo.receipt(who.tenantId(),who.branchId(),request.confirmKey());
        if(!prior.isEmpty()) {
            var r=prior.getFirst();
            if(!r.ingredientId().equals(id) || r.quantity().compareTo(request.quantity())!=0 || r.unitCost().compareTo(request.unitCost())!=0) throw new InventoryException(409,"Idempotency key reused with different content");
            return r;
        }
        var ingredient=repo.get(who.tenantId(),id,true);
        if("SEMI_FINISHED".equals(ingredient.kind())) throw new InventoryException(409,"Use production batches to receive tracked semi-finished lots");
        if(!ingredient.isActive()) throw new InventoryException(409,"Inactive ingredient cannot receive opening stock");
        long existing=repo.jdbc().queryForObject("select count(*) from stock_balances where tenant_id=? and branch_id=? and ingredient_id=?",Long.class,who.tenantId(),who.branchId(),id);
        long movements=repo.jdbc().queryForObject("select count(*) from stock_movements where tenant_id=? and branch_id=? and ingredient_id=?",Long.class,who.tenantId(),who.branchId(),id);
        if(existing>0 || movements>0) throw new InventoryException(409,"Opening stock must precede all stock transactions");
        BigDecimal total=repo.jdbc().queryForObject("select cost_quantity from ingredients where tenant_id=? and ingredient_id=?",BigDecimal.class,who.tenantId(),id);
        BigDecimal cost=weightedCost(total,ingredient.avgCost(),request.quantity(),request.unitCost());
        UUID receiptId=UUID.randomUUID();
        ReceiptValuation.baseline(repo.jdbc(),who.tenantId(),id,total,ingredient.avgCost());
        ReceiptValuation.record(repo.jdbc(),who.tenantId(),id,receiptId,null,request.quantity(),request.quantity().multiply(request.unitCost()));
        cost=repo.jdbc().queryForObject("select round(sum(amount)/sum(quantity),2) from inventory_valuation_events where tenant_id=? and ingredient_id=? and active",BigDecimal.class,who.tenantId(),id);
        repo.jdbc().update("insert into stock_receipts(receipt_id,tenant_id,branch_id,ingredient_id,source,quantity,unit_cost,confirm_key,confirmed_by) values (?,?,?,?,'OPENING',?,?,?,?)",receiptId,who.tenantId(),who.branchId(),id,request.quantity(),request.unitCost(),request.confirmKey(),who.userId());
        repo.jdbc().update("insert into stock_balances(tenant_id,branch_id,ingredient_id,quantity) values (?,?,?,?)",who.tenantId(),who.branchId(),id,request.quantity());
        repo.jdbc().update("insert into stock_movements(tenant_id,branch_id,ingredient_id,qty_change,balance_after,reason,ref_id,cost_at_moment,created_by) values (?,?,?,?,?,'RECEIPT',?,?,?)",who.tenantId(),who.branchId(),id,request.quantity(),request.quantity(),receiptId,cost,who.userId());
        repo.jdbc().update("update ingredients set avg_cost=?,cost_quantity=cost_quantity+?,version=version+1 where tenant_id=? and ingredient_id=?",cost,request.quantity(),who.tenantId(),id);
        return new Receipt(receiptId,id,who.tenantId(),who.branchId(),request.confirmKey(),request.quantity(),request.unitCost());
    }
    public static BigDecimal weightedCost(BigDecimal quantity,BigDecimal cost,BigDecimal added,BigDecimal price) {
        return quantity.multiply(cost).add(added.multiply(price)).divide(quantity.add(added),2,RoundingMode.HALF_UP);
    }
    public static String etag(Ingredient i) { return "\""+i.ingredientId()+":"+i.version()+"\""; }
}
