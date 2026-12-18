package com.bf.auth.service.impl;

import com.bf.auth.client.SepayClient;
import com.bf.auth.config.SepayProperties;
import com.bf.auth.config.SepayProperties.Connection;
import com.bf.auth.dto.request.SepayWebhook;
import com.bf.auth.service.SepayService;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrCode;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
@EnableConfigurationProperties(SepayProperties.class)
public class SepayServiceImpl implements SepayService {
    private static final Pattern REFERENCE = Pattern.compile("(?<![A-Z0-9])(?:SEVQR *)?([ST][A-Z0-9]{12})(?![A-Z0-9])");

    private static final ZoneId BANK_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private static final DateTimeFormatter BANK_DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(ResolverStyle.STRICT);

    private final ObjectMapper json = new ObjectMapper()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);

    private final SepayProperties properties;

    private final SepayClient client;

    @Override
    public Optional<Connection> connection(UUID tenant, UUID branch) {
        return Optional.ofNullable(properties.connection(tenant, branch));
    }

    @Override
    public VietQrCode generate(Connection connection, String bankBin, String account, String reference, long amount) {
        requireAccount(connection, bankBin, account);
        return client.generate(connection, reference, amount);
    }

    @Override
    public Optional<VietQrTransfer> authenticate(UUID tenant, UUID branch, String timestamp, String signature,
                                                 byte[] body) {
        Connection connection = requireConnection(tenant, branch);
        verifySignature(connection.webhookSecret(), timestamp, signature, body);
        SepayWebhook event;
        try {
            event = json.readValue(body, SepayWebhook.class);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid SePay payload");
        }
        if (event == null || event.id() == null || event.id() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid SePay transaction ID");
        }
        if (event.id() == 0 || !"in".equals(event.transferType())
                || !matchesAccount(connection, event.gateway(), event.accountNumber(), event.subAccount())) {
            return Optional.empty();
        }
        return reference(event.content()).map(ref -> transfer(ref, connection.receivingAccount(), event.transferAmount(),
                event.transactionDate(), event.id().toString(), event.referenceCode()));
    }

    @Override
    public List<VietQrTransfer> lookup(UUID tenant, UUID branch, String bankBin, String account, String reference) {
        Connection connection = requireConnection(tenant, branch);
        requireAccount(connection, bankBin, account);
        return client.lookup(connection, reference).stream()
                .filter(row -> connection.bankAccountId().equals(row.bankAccountId()) && "in".equals(row.direction())
                        && matchesAccount(connection, row.bank(), row.account(), row.va()))
                .filter(row -> reference(row.content()).filter(reference::equals).isPresent())
                .map(row -> transfer(reference, connection.receivingAccount(), row.amount(), row.date(), row.id(),
                        row.bankReference()))
                .toList();
    }

    private Connection requireConnection(UUID tenant, UUID branch) {
        return connection(tenant, branch).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "SePay connection is not configured"));
    }

    private static void requireAccount(Connection connection, String bankBin, String account) {
        if (connection.bankBin() == null || !connection.bankBin().matches("[0-9]{6}")
                || connection.accountNumber() == null || !connection.accountNumber().matches("[A-Za-z0-9]{1,34}")
                || !connection.receivingAccount().matches("[A-Za-z0-9]{1,34}")
                || connection.bankName() == null || connection.bankName().isBlank()
                || connection.bankAccountId() == null || connection.apiToken() == null || connection.apiToken().isBlank()
                || connection.webhookSecret() == null || connection.webhookSecret().length() < 32) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "SePay connection is incomplete");
        }
        if (!connection.bankBin().equals(bankBin) || !connection.receivingAccount().equals(account)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Receiving account is not linked to this SePay connection");
        }
    }

    private static boolean matchesAccount(Connection connection, String bank, String account, String virtualAccount) {
        return bank != null && bank.equalsIgnoreCase(connection.bankName())
                && account != null && account.equals(connection.accountNumber())
                && (connection.receivingAccount().equals(account)
                        ? virtualAccount == null || virtualAccount.isBlank()
                        : connection.receivingAccount().equals(virtualAccount));
    }

    private static Optional<String> reference(String content) {
        if (content == null) {
            return Optional.empty();
        }
        var match = REFERENCE.matcher(content);
        if (!match.find()) {
            return Optional.empty();
        }
        String value = match.group(1);
        return match.find() ? Optional.empty() : Optional.of(value);
    }

    private static VietQrTransfer transfer(String reference, String account, Long amount, String date, String id,
                                           String bankReference) {
        if (amount == null || amount <= 0 || date == null || id == null || id.isBlank()
                || id.length() > 128 || bankReference == null || bankReference.isBlank() || bankReference.length() > 122) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Incomplete SePay bank transaction");
        }
        try {
            long occurred = LocalDateTime.parse(date, BANK_DATE).atZone(BANK_ZONE).toInstant().toEpochMilli();
            return new VietQrTransfer(reference, account, amount, "C", id, "sepay:" + bankReference.trim(), occurred);
        } catch (DateTimeParseException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid SePay transaction date");
        }
    }

    private static void verifySignature(String secret, String timestamp, String signature, byte[] body) {
        if (secret == null || secret.length() < 32 || !timestamp.matches("[0-9]{1,12}")
                || !signature.matches("sha256=[a-f0-9]{64}") || body.length > 16384
                || Math.abs(Instant.now().getEpochSecond() - Long.parseLong(timestamp)) > 300) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid SePay signature");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.US_ASCII));
            byte[] received = HexFormat.of().parseHex(signature.substring(7));
            if (!MessageDigest.isEqual(mac.doFinal(body), received)) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid SePay signature");
            }
        } catch (GeneralSecurityException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "SePay signature verification unavailable");
        }
    }
}
