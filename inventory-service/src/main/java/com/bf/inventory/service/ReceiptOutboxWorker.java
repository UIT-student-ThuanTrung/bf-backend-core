package com.bf.inventory.service;

import com.bf.inventory.security.InventoryIdentity;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@EnableScheduling
public class ReceiptOutboxWorker {
    private final ReceiptOutboxDispatcher dispatcher;private final String scopes;
    public ReceiptOutboxWorker(ReceiptOutboxDispatcher dispatcher,@Value("${inventory.receipt-outbox.scopes:}") String scopes){this.dispatcher=dispatcher;this.scopes=scopes;}
    @Scheduled(fixedDelayString="${inventory.receipt-outbox.delay-ms:10000}")
    public void dispatch(){
        if(scopes.isBlank())return;
        for(String scope:scopes.split(",")){
            try{String[] ids=scope.trim().split("/");if(ids.length!=2)throw new IllegalArgumentException("Expected tenant/branch pair");dispatcher.dispatch(new InventoryIdentity(UUID.fromString(ids[0]),UUID.fromString(ids[1]),null,"INVENTORY_RELAY"));}
            catch(RuntimeException e){org.slf4j.LoggerFactory.getLogger(ReceiptOutboxWorker.class).warn("Receipt outbox scope could not be dispatched: {}",e.getClass().getSimpleName());}
        }
    }
}
