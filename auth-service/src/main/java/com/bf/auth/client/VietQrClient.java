package com.bf.auth.client;

import com.bf.common.dto.request.VietQrGenerationRequest;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrCode;
import com.bf.common.dto.response.VietQrToken;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
public class VietQrClient {
    private final RestClient http;

    private final String username;

    private final String password;

    private final Map<String, String> bankCodes;

    public VietQrClient(
            @Value("${auth.vietqr.url:https://dev.vietqr.org/vqr}") String url,
            @Value("${auth.vietqr.username:}") String username,
            @Value("${auth.vietqr.password:}") String password,
            @Value("#{${auth.vietqr.bank-codes:{'970422':'MB','970418':'BIDV'}}}") Map<String, String> bankCodes
    ) {
        URI endpoint = URI.create(url);
        if (!"https".equals(endpoint.getScheme()) || endpoint.getHost() == null
                || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null) {
            throw new IllegalArgumentException("VietQR requires an HTTPS API base URL");
        }
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(3000);
        this.http = RestClient.builder().baseUrl(url).requestFactory(factory).build();
        this.username = username;
        this.password = password;
        this.bankCodes = Map.copyOf(bankCodes);
    }

    public VietQrCode generate(String bin, String account, String name, VietQrGenerationRequest request) {
        String bankCode = bankCodes.get(bin);
        if (bankCode == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bank is not configured for VietQR");
        }
        try {
            String token = providerToken();
            String accountName = Normalizer.normalize(name, Normalizer.Form.NFD)
                    .replaceAll("\\p{M}+", "").toUpperCase(Locale.ROOT).replace('Đ', 'D');
            var payload = Map.of("bankCode", bankCode, "bankAccount", account, "userBankName", accountName,
                    "content", request.reference(), "orderId", request.reference(), "qrType", 0,
                    "transType", "C", "amount", request.amount());
            Generated response = http.post().uri("/api/qr/generate-customer")
                    .headers(headers -> headers.setBearerAuth(token))
                    .body(payload).retrieve().body(Generated.class);
            if (response == null || !request.reference().equals(response.orderId())
                    || !account.equals(response.bankAccount()) || response.amount() == null
                    || new BigDecimal(response.amount()).compareTo(BigDecimal.valueOf(request.amount())) != 0
                    || response.qrCode() == null || response.qrCode().isBlank() || response.qrCode().length() > 2048) {
                throw unavailable();
            }
            String callbackAccount = response.vaAccount();
            if (callbackAccount != null && callbackAccount.length() > 34) {
                throw unavailable();
            }
            return new VietQrCode(response.qrCode(), account, callbackAccount);
        } catch (RestClientException | NumberFormatException failure) {
            throw unavailable();
        }
    }

    public List<VietQrTransfer> lookup(String account, String reference) {
        try {
            String token = providerToken();
            // This checksum is required by the provider protocol. HTTPS and the bearer token authenticate the request.
            String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("MD5")
                    .digest((account + username).getBytes(StandardCharsets.UTF_8)));
            Checked[] found = http.post().uri("/api/transactions/check-order")
                    .headers(headers -> headers.setBearerAuth(token))
                    .body(Map.of("bankAccount", account, "type", 0, "value", reference, "checkSum", checksum))
                    .retrieve().body(Checked[].class);
            if (found == null) {
                throw unavailable();
            }
            return Arrays.stream(found)
                    .filter(result -> Integer.valueOf(1).equals(result.status()) && "C".equals(result.transType()))
                    .map(result -> checkedTransfer(account, reference, result))
                    .toList();
        } catch (RestClientException | NoSuchAlgorithmException | NumberFormatException failure) {
            throw unavailable();
        }
    }

    private static VietQrTransfer checkedTransfer(String account, String reference, Checked result) {
        String id = result.referenceNumber();
        String time = result.timePaid();
        if (!reference.equals(result.orderId()) || id == null || id.isBlank() || id.length() > 128
                || result.amount() == null || result.amount() <= 0 || time == null
                || !time.matches("[0-9]{10}|[0-9]{13}") || !Long.valueOf(0).equals(result.amountRefunded())) {
            throw unavailable();
        }
        long timestamp = Long.parseLong(time) * (time.length() == 10 ? 1000 : 1);
        return new VietQrTransfer(reference, account, result.amount(), "C", id, id, timestamp);
    }

    private String providerToken() {
        if (username.isBlank() || password.isBlank()) {
            throw unavailable();
        }
        VietQrToken token = http.post().uri("/api/token_generate")
                .headers(headers -> headers.setBasicAuth(username, password))
                .retrieve().body(VietQrToken.class);
        if (token == null || token.accessToken() == null || token.accessToken().isBlank()) {
            throw unavailable();
        }
        return token.accessToken();
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "VietQR QR generation unavailable");
    }

    private record Generated(String orderId, String bankAccount, String vaAccount, String amount, String qrCode) {}

    private record Checked(String orderId, String referenceNumber, Long amount, String transType,
            Integer status, String timePaid, Long amountRefunded) {}
}
