package com.bf.auth.client;

import com.bf.auth.config.BankHubProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriBuilder;

@Component
@EnableConfigurationProperties(BankHubProperties.class)
public class BankHubClient {
    private final BankHubProperties properties;

    private final RestClient http;

    private final ObjectMapper json = new ObjectMapper();

    private String token;

    private Instant renewAt = Instant.EPOCH;

    public BankHubClient(BankHubProperties properties) {
        this.properties = properties;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1500);
        factory.setReadTimeout(2500);
        String host = properties.sandbox() ? "https://bankhub-api-sandbox.sepay.vn" : "https://bankhub-api.sepay.vn";
        http = RestClient.builder().baseUrl(host + "/v1").requestFactory(factory).build();
    }

    public UUID ensureCompany(String name) {
        var found = get(builder -> builder.path("/company").queryParam("q", name).build());
        for (JsonNode company : rows(found)) {
            if (name.equals(value(company, "full_name"))) {
                return xid(company, "xid");
            }
        }
        var created = post("/company/create", Map.of("full_name", name, "status", "Active"));
        return xid(created.path("data"), "xid");
    }

    public void setTransactionAmount(UUID company) {
        post("/company/edit/" + company, Map.of("transaction_amount", Long.toString(properties.transactionAmount())));
    }

    public URI link(UUID company) {
        var response = post("/link-token/create", Map.of("company_xid", company.toString(), "purpose",
                "LINK_BANK_ACCOUNT", "is_mobile_app", 0, "language", "vi"));
        try {
            URI url = URI.create(value(response, "hosted_link_url"));
            if ("https".equals(url.getScheme()) && url.getUserInfo() == null && url.getPort() == -1
                    && ("bankhub.sepay.vn".equals(url.getHost()) || "bankhub-sandbox.sepay.vn".equals(url.getHost()))
                    && url.getPath().startsWith("/link/")) {
                return url;
            }
        } catch (IllegalArgumentException ex) {
            throw invalidResponse();
        }
        throw invalidResponse();
    }

    public List<Account> accounts(UUID company) {
        var list = new ArrayList<Account>();
        int page = 1;
        while (page <= 20) {
            int current = page;
            var response = get(builder -> builder.path("/bank-account").queryParam("company_xid", company)
                    .queryParam("per_page", 100).queryParam("page", current).build());
            for (JsonNode row : rows(response)) {
                var account = account(row);
                if (!company.equals(account.companyId())) {
                    throw invalidResponse();
                }
                if (account.active()) {
                    list.add(account);
                }
            }
            if (!hasMore(response)) {
                return List.copyOf(list);
            }
            page++;
        }
        throw invalidResponse();
    }

    public Account account(UUID id) {
        var result = account(get(builder -> builder.path("/bank-account/{id}").build(id)).path("data"));
        if (!id.equals(result.id())) {
            throw invalidResponse();
        }
        return result;
    }

    public String companyName(UUID id) {
        var data = get(builder -> builder.path("/company/{id}").build(id)).path("data");
        if (!id.equals(xid(data, "xid"))) {
            throw invalidResponse();
        }
        return value(data, "full_name");
    }

    public Transaction transaction(String id) {
        var result = transaction(get(builder -> builder.path("/transaction/{id}").build(id)).path("data"));
        if (!id.equals(result.id())) {
            throw invalidResponse();
        }
        return result;
    }

    public List<Transaction> transactions(UUID company, UUID account, String reference) {
        var result = get(builder -> builder.path("/transaction").queryParam("company_xid", company)
                .queryParam("bank_account_xid", account).queryParam("transfer_type", "credit")
                .queryParam("q", reference).queryParam("per_page", 100).build());
        var transactions = new ArrayList<Transaction>();
        for (JsonNode row : rows(result)) {
            transactions.add(transaction(row));
        }
        if (hasMore(result)) {
            throw invalidResponse();
        }
        return List.copyOf(transactions);
    }

    private JsonNode get(Function<UriBuilder, URI> url) {
        return exchange(access -> http.get().uri(url).headers(h -> h.setBearerAuth(access)).retrieve().body(String.class));
    }

    private JsonNode post(String path, Map<String, ?> body) {
        return exchange(access -> http.post().uri(path).headers(h -> h.setBearerAuth(access))
                .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(String.class));
    }

    private JsonNode exchange(Function<String, String> request) {
        try {
            String access = accessToken();
            try {
                return read(request.apply(access));
            } catch (RestClientResponseException ex) {
                if (ex.getStatusCode().value() != 401) {
                    throw ex;
                }
                invalidate(access);
                return read(request.apply(accessToken()));
            }
        } catch (RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "SePay Bank Hub request failed");
        }
    }

    private synchronized String accessToken() {
        if (!properties.configured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "SePay Bank Hub is not configured");
        }
        if (Instant.now().isBefore(renewAt)) {
            return token;
        }
        JsonNode response = read(http.post().uri("/token").headers(h -> h.setBasicAuth(
                        properties.clientId(), properties.clientSecret()))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(new LinkedMultiValueMap<String, String>())
                .retrieve().body(String.class));
        token = value(response, "access_token");
        if (token.isBlank()) {
            throw invalidResponse();
        }
        renewAt = Instant.now().plusSeconds(20);
        return token;
    }

    private synchronized void invalidate(String rejected) {
        if (rejected.equals(token)) {
            renewAt = Instant.EPOCH;
        }
    }

    private JsonNode read(String response) {
        try {
            if (response != null) {
                var result = json.readTree(response);
                if (result != null && result.isObject()) {
                    return result;
                }
            }
        } catch (IOException ex) {
            throw invalidResponse();
        }
        throw invalidResponse();
    }

    private static JsonNode rows(JsonNode result) {
        var data = result.path("data");
        if (!data.isArray()) {
            throw invalidResponse();
        }
        return data;
    }

    private static boolean hasMore(JsonNode response) {
        var meta = response.path("meta").path("has_more");
        if (!meta.isBoolean()) {
            throw invalidResponse();
        }
        return meta.booleanValue();
    }

    private static Account account(JsonNode row) {
        return new Account(xid(row, "xid"), xid(row, "company_xid"), value(row, "bank_bin"),
                value(row, "brand_name"), value(row, "account_number"), value(row, "account_holder_name"),
                "1".equals(value(row, "active")) && "1".equals(value(row, "bank_api_connected")));
    }

    private static Transaction transaction(JsonNode row) {
        var amount = row.path("amount");
        if (!amount.isNumber() || !amount.canConvertToExactIntegral() || !amount.canConvertToLong()) {
            throw invalidResponse();
        }
        return new Transaction(value(row, "transaction_id"), xid(row, "company_xid"), xid(row, "bank_account_xid"),
                value(row, "account_number"), value(row, "transfer_type"), value(row, "transaction_date"),
                amount.longValue(), value(row, "transaction_content"), value(row, "reference_number"));
    }

    private static UUID xid(JsonNode value, String key) {
        try {
            return UUID.fromString(value(value, key));
        } catch (IllegalArgumentException ex) {
            throw invalidResponse();
        }
    }

    private static String value(JsonNode row, String key) {
        return row.path(key).asText("");
    }

    private static ResponseStatusException invalidResponse() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid SePay Bank Hub response");
    }

    public record Account(UUID id, UUID companyId, String bankBin, String bankName, String accountNumber,
                          String accountName, boolean active) {
    }

    public record Transaction(String id, UUID companyId, UUID accountId, String accountNumber, String direction,
                              String date, long amount, String content, String bankReference) {
    }
}
