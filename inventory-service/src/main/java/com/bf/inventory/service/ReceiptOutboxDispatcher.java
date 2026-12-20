package com.bf.inventory.service;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.api.InventoryException;
import com.bf.inventory.security.InventoryIdentity;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.UUID;

/** At-least-once HTTP transport. Never runs while a stock transaction is holding locks. */
@Service
public class ReceiptOutboxDispatcher {
    private final ReceiptOutbox outbox;
    private final RestClient client;
    private final String secret;

    public ReceiptOutboxDispatcher(
            ReceiptOutbox outbox,
            @Value("${services.cashflow.url:http://localhost:8087}") String url,
            @Value("${inventory.cashflow-secret:}") String secret) {
        this.outbox = outbox;
        this.secret = secret;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        client = RestClient.builder().baseUrl(url).requestFactory(factory).build();
    }

    public int dispatch(InventoryIdentity who) {
        return dispatch(who, null);
    }

    public void sendPayment(InventoryIdentity who, UUID payment) {
        if (payment != null && !secret.isBlank()) {
            dispatch(new InventoryIdentity(who.tenantId(), who.branchId(), null, "INVENTORY_RELAY"), payment);
        }
    }

    private int dispatch(InventoryIdentity who, UUID payment) {
        if (secret.isBlank()) {
            throw new InventoryException(503, "Cashflow transport credential is not configured");
        }
        int delivered = 0;
        for (var event : outbox.pending(who, payment)) {
            boolean success;
            try {
                var response =
                        client.post()
                                .uri(
                                        event.shiftId() == null
                                                ? "/internal/receipt-expenses"
                                                : "/internal/cashflow/receipt-drawer")
                                .header("X-Inventory-Secret", secret)
                                .body(event)
                                .retrieve()
                                .body(new ParameterizedTypeReference<ApiResponse<Void>>() {});
                success = response != null && response.success();
            } catch (RestClientException e) {
                success = false;
            }
            outbox.result(who, event.eventId(), success);
            if (success) {
                delivered++;
            }
        }
        return delivered;
    }
}
