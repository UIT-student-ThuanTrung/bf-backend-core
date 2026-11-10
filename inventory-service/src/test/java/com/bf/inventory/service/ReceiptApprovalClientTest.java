package com.bf.inventory.service;

import com.bf.inventory.security.InventoryIdentity;
import java.util.UUID;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ReceiptApprovalClientTest {
    @Test void validatesAuthorityResponseAndRejectsFingerprintMismatch()throws Exception{
        var who=new InventoryIdentity(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"STOREKEEPER");UUID id=UUID.randomUUID(),receipt=UUID.randomUUID();
        String fingerprint="a".repeat(64);
        var approval=new ReceiptApprovalClient.Approval(id,who.tenantId(),who.branchId(),"RECEIPT_PRICE_VARIANCE",receipt,fingerprint,who.userId(),UUID.randomUUID(),Instant.now().plusSeconds(60));
        var mapper=tools.jackson.databind.json.JsonMapper.builder().findAndAddModules().build();byte[] body=mapper.writeValueAsBytes(com.bf.common.dto.ApiResponse.success(approval));
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/v1/auth/receipt-approvals",exchange->{exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();});server.start();
        try{var client=new ReceiptApprovalClient("http://127.0.0.1:"+server.getAddress().getPort(),"test-only-gateway");assertThat(client.verify(who,id,receipt,fingerprint,"RECEIPT_PRICE_VARIANCE")).isTrue();assertThatThrownBy(()->client.verify(who,id,receipt,"b".repeat(64),"RECEIPT_PRICE_VARIANCE")).hasMessageContaining("does not match");assertThat(client.verify(who,null,receipt,fingerprint,"RECEIPT_PRICE_VARIANCE")).isFalse();}finally{server.stop(0);}
    }
}
