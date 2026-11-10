package com.bf.inventory.service;

import com.bf.inventory.api.PurchaseModels.*;
import com.bf.inventory.security.InventoryIdentity;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Network verification is deliberately outside the stock transaction/locks. */
@Service
public class PurchaseConfirmation {
    private final PurchaseService service;private final ReceiptApprovalClient approvals;
    public PurchaseConfirmation(PurchaseService service,ReceiptApprovalClient approvals){this.service=service;this.approvals=approvals;}
    public Receipt confirm(InventoryIdentity who,UUID id,String etag,Confirm request){
        var current=service.get(who,id);
        if(current.status().equals("CONFIRMED"))return service.confirm(who,id,etag,request,null,false);
        var quote=service.quote(who,id);
        var grant=quote.warnings().stream().anyMatch(Warning::approvalRequired)?approvals.verifyGrant(who,request.approvalId(),id,quote.fingerprint(),"RECEIPT_PRICE_VARIANCE"):null;
        return service.confirm(who,id,etag,request,quote.fingerprint(),grant!=null,grant==null?null:grant.expiresAt());
    }
}
