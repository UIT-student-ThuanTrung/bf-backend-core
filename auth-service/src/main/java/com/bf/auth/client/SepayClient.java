package com.bf.auth.client;

import com.bf.auth.config.SepayProperties.Connection;
import com.bf.common.dto.response.VietQrCode;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

@Component
public class SepayClient {
    private final RestClient http;

    private final RestClient sandbox;

    public SepayClient() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        var builder = RestClient.builder().requestFactory(factory);
        http = builder.clone().baseUrl("https://userapi.sepay.vn/v2").build();
        sandbox = builder.baseUrl("https://userapi-sandbox.sepay.vn/v2").build();
    }

    public VietQrCode generate(Connection connection, String reference, long amount) {
        return generate(connection.bankBin(), connection.receivingAccount(), reference, amount);
    }

    public VietQrCode generate(String bankBin, String account, String reference, long amount) {
        String url = UriComponentsBuilder.fromUriString("https://vietqr.app/img")
                .queryParam("acc", account)
                .queryParam("bank", bankBin)
                .queryParam("amount", amount)
                .queryParam("des", "SEVQR " + reference)
                .queryParam("template", "qronly")
                .build().encode().toUriString();
        return new VietQrCode(url, account, null, reference);
    }

    public List<Transaction> lookup(Connection connection, String reference) {
        try {
            RestClient api = connection.sandbox() ? sandbox : http;
            TransactionList result = api.get().uri(builder -> builder.path("/transactions")
                            .queryParam("q", reference).queryParam("bank_account_id", connection.bankAccountId())
                            .queryParam("transfer_type", "in").queryParam("per_page", 100).build())
                    .headers(headers -> headers.setBearerAuth(connection.apiToken()))
                    .retrieve().body(TransactionList.class);
            if (result == null || !"success".equals(result.status()) || result.data() == null
                    || result.meta() == null || result.meta().pagination() == null
                    || !Boolean.FALSE.equals(result.meta().pagination().hasMore())) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Incomplete SePay transaction lookup");
            }
            return result.data();
        } catch (RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "SePay transaction lookup unavailable");
        }
    }

    public record Transaction(String id, @JsonProperty("bank_account_id") UUID bankAccountId,
                              @JsonProperty("account_number") String account, String va,
                              @JsonProperty("bank_brand_name") String bank,
                              @JsonProperty("transfer_type") String direction,
                              @JsonProperty("transaction_date") String date,
                              @JsonProperty("amount_in") Long amount,
                              @JsonProperty("transaction_content") String content,
                              @JsonProperty("reference_number") String bankReference) {
    }

    private record TransactionList(String status, List<Transaction> data, Meta meta) {
    }

    private record Meta(Pagination pagination) {
    }

    private record Pagination(@JsonProperty("has_more") Boolean hasMore) {
    }
}
