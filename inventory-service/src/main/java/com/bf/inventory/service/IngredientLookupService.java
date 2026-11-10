package com.bf.inventory.service;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.api.InventoryModels.Ingredient;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.security.InventoryIdentity;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class IngredientLookupService {
    private final InventoryRepository repository;
    public IngredientLookupService(InventoryRepository repository){this.repository=repository;}
    public void barcode(InventoryIdentity who,UUID id,String value){
        if(who==null||!Set.of("OWNER","MANAGER").contains(who.role()))throw new InventoryException(403,"Manager permission required");
        repository.scope(who);repository.get(who.tenantId(),id,true);
        repository.jdbc().update("update ingredients set barcode=?,version=version+1 where tenant_id=? and ingredient_id=?",value.trim(),who.tenantId(),id);
    }
    @Transactional(readOnly=true)
    public List<Ingredient> lookup(InventoryIdentity who,String q){
        if(who==null||!Set.of("OWNER","MANAGER","STOREKEEPER").contains(who.role()))throw new InventoryException(403,"Ingredient lookup permission required");
        if(q==null||q.isBlank()||q.length()>120)throw new InventoryException(400,"Search between 1 and 120 characters required");repository.scope(who);
        var ids=repository.jdbc().query("select ingredient_id from ingredients where tenant_id=? and is_active and (barcode=? or ingredient_code=upper(?) or position(lower(?) in lower(name))>0) order by name,ingredient_id limit 20",(r,n)->r.getObject(1,UUID.class),who.tenantId(),q,q,q);
        return ids.stream().map(id->repository.get(who.tenantId(),id,false)).toList();
    }
}
