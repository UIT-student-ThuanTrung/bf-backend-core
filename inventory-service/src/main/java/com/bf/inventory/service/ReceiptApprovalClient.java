package com.bf.inventory.service;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.api.InventoryException;
import com.bf.inventory.security.InventoryIdentity;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class ReceiptApprovalClient {
    public record Approval(UUID requestId,UUID tenantId,UUID branchId,String actionType,UUID targetId,String fingerprint,UUID requestedBy,UUID approvedBy,Instant expiresAt) {}
    private final RestClient client;private final String secret;
    public ReceiptApprovalClient(@Value("${services.auth.url:http://localhost:8083}") String url,@Value("${inventory.internal-secret}") String secret){
        var factory=new SimpleClientHttpRequestFactory();factory.setConnectTimeout(2000);factory.setReadTimeout(3000);client=RestClient.builder().baseUrl(url).requestFactory(factory).build();this.secret=secret;
    }
    public boolean verify(InventoryIdentity who,UUID approvalId,UUID receipt,String fingerprint,String action){
        return verifyGrant(who,approvalId,receipt,fingerprint,action)!=null;
    }
    public Approval verifyGrant(InventoryIdentity who,UUID approvalId,UUID receipt,String fingerprint,String action){
        if(approvalId==null)return null;
        ApiResponse<Approval> result;
        try{result=client.get().uri("/api/v1/auth/receipt-approvals/{id}",approvalId).header("X-Internal-Secret",secret).header("X-Tenant-Id",who.tenantId().toString()).header("X-Branch-Id",who.branchId().toString()).header("X-User-Id",who.userId().toString()).header("X-User-Role",who.role()).retrieve().body(new ParameterizedTypeReference<ApiResponse<Approval>>(){});}
        catch(org.springframework.web.client.HttpClientErrorException e){throw new InventoryException(403,"Approval missing, expired or rejected by authority");}
        catch(RestClientException e){throw new InventoryException(503,"Approval authority unavailable");}
        if(result==null||!result.success()||result.data()==null)throw new InventoryException(403,"Invalid approval response");
        var a=result.data();
        if(!approvalId.equals(a.requestId())||!who.tenantId().equals(a.tenantId())||!who.branchId().equals(a.branchId())||!who.userId().equals(a.requestedBy())||a.approvedBy()==null||!receipt.equals(a.targetId())||!action.equals(a.actionType())||!fingerprint.equals(a.fingerprint())||a.expiresAt()==null||!a.expiresAt().isAfter(Instant.now()))throw new InventoryException(403,"Approval does not match receipt version, scope or content");
        return a;
    }
}
