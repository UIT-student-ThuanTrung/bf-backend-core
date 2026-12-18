package com.bf.auth.service.impl;

import com.bf.auth.client.BankHubClient;
import com.bf.auth.client.BankHubClient.Account;
import com.bf.auth.client.BankHubClient.Transaction;
import com.bf.auth.client.SepayClient;
import com.bf.auth.config.BankHubProperties;
import com.bf.auth.dto.request.UpdatePaymentSettingsRequest;
import com.bf.auth.dto.response.BankHubAccountResponse;
import com.bf.auth.dto.response.BankHubLinkResponse;
import com.bf.auth.dto.response.PaymentSettingsResponse;
import com.bf.auth.entity.BranchBankHubConnection;
import com.bf.auth.repository.BranchBankHubConnectionRepository;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.service.AuthSqlScope;
import com.bf.auth.service.BankHubService;
import com.bf.auth.service.BranchPaymentReader;
import com.bf.auth.service.PaymentSettingsService;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.BankHubCredit;
import com.bf.common.dto.response.VietQrCode;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.VietQrCredentials;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class BankHubServiceImpl implements BankHubService {
    private static final Pattern COMPANY = Pattern.compile("BF ([a-f0-9-]{36}) ([a-f0-9-]{36})");

    private static final Pattern REFERENCE = Pattern.compile("(?<![A-Z0-9])(?:SEVQR *)?([UWJK][A-Z0-9]{12})(?![A-Z0-9])");

    private static final ZoneId BANK_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final BankHubProperties properties;

    private final BranchRepository branches;

    private final BranchBankHubConnectionRepository connections;

    private final AuthSqlScope sqlScope;

    private final BankHubClient bankHub;

    private final SepayClient qr;

    private final PaymentSettingsService settings;

    private final BranchPaymentReader paymentReader;

    @Override
    @Transactional
    public BankHubLinkResponse start(UUID branch) {
        UUID tenant = TenantContextHolder.requireTenantId();
        requireConfigured();
        lockBranch(tenant, branch);
        var connection = find(tenant, branch).orElseGet(() -> {
            UUID companyId = bankHub.ensureCompany("BF " + tenant + " " + branch);
            bankHub.setTransactionAmount(companyId);
            return connections.save(new BranchBankHubConnection(tenant, branch, companyId, properties.sandbox()));
        });
        return new BankHubLinkResponse(bankHub.link(connection.getCompanyXid()).toString());
    }

    @Override
    @Transactional(readOnly = true)
    public List<BankHubAccountResponse> accounts(UUID branch) {
        UUID tenant = TenantContextHolder.requireTenantId();
        branches.findByIdAndTenantId(branch, tenant).orElseThrow(BankHubServiceImpl::branchNotFound);
        if (!properties.configured()) {
            return List.of();
        }
        return find(tenant, branch).map(connection -> bankHub.accounts(connection.getCompanyXid()).stream()
                .filter(BankHubServiceImpl::usable)
                .map(account -> new BankHubAccountResponse(account.id(), account.bankBin(), account.bankName(),
                        account.accountNumber(), account.accountName(), account.id().equals(connection.getAccountXid())))
                .toList()).orElseGet(List::of);
    }

    @Override
    @Transactional
    public PaymentSettingsResponse select(UUID branch, UUID accountId) {
        UUID tenant = TenantContextHolder.requireTenantId();
        requireConfigured();
        lockBranch(tenant, branch);
        var connection = requireConnection(tenant, branch);
        Account account = connectedAccount(connection, accountId);
        var current = settings.get(branch);
        if (account.id().equals(connection.getAccountXid()) && account.accountNumber().equals(current.accountNumber())
                && account.bankBin().equals(current.bankBin()) && account.accountName().equals(current.accountName())) {
            return current;
        }
        connection.setAccountXid(account.id());
        settings.update(branch, new UpdatePaymentSettingsRequest(current.cashEnabled(), false,
                current.cardEnabled(), current.walletEnabled(), current.vatRate(), account.bankBin(),
                account.accountNumber(), account.accountName(), null));
        paymentReader.read(tenant, branch).ifPresent(payment -> {
            payment.clearVietQrVerification();
            payment.setUpdatedAt(Instant.now());
        });
        return settings.get(branch);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean selected(UUID tenant, UUID branch) {
        return find(tenant, branch).map(BranchBankHubConnection::getAccountXid).isPresent();
    }

    @Override
    public String paymentPrefix() {
        return properties.sandbox() ? "J" : "U";
    }

    @Override
    public String verificationPrefix() {
        return properties.sandbox() ? "K" : "W";
    }

    @Override
    @Transactional(readOnly = true)
    public VietQrCode generate(UUID tenant, UUID branch, String bin, String account, String reference, long amount) {
        var connection = requireConnection(tenant, branch);
        Account linked = connectedAccount(connection, connection.getAccountXid());
        if (!linked.bankBin().equals(bin) || !linked.accountNumber().equals(account)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Choose the receiving account linked in Bank Hub");
        }
        return qr.generate(bin, account, reference, amount);
    }

    @Override
    @Transactional(readOnly = true)
    public List<VietQrTransfer> lookup(UUID tenant, UUID branch, String account, String reference) {
        if (!reference.startsWith(paymentPrefix())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bank Hub reference belongs to another environment");
        }
        var connection = requireConnection(tenant, branch);
        Account linked = connectedAccount(connection, connection.getAccountXid());
        if (!linked.accountNumber().equals(account)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bank Hub receiving account has changed");
        }
        return bankHub.transactions(connection.getCompanyXid(), linked.id(), reference).stream()
                .filter(row -> matches(connection, row) && linked.accountNumber().equals(row.accountNumber()))
                .filter(row -> reference(row.content()).filter(reference::equals).isPresent())
                .map(row -> toTransfer(row, reference))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BankHubCredit> authenticateCredit(String authorization, String direction, String transactionId) {
        requireConfigured();
        if (!VietQrCredentials.matches("Apikey " + properties.ipnKey(), authorization)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid Bank Hub IPN key");
        }
        if (!"credit".equals(direction)) {
            return Optional.empty();
        }
        if (transactionId == null || !transactionId.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Bank Hub transaction ID");
        }
        Transaction transaction = bankHub.transaction(transactionId);
        var reference = reference(transaction.content());
        if (!"credit".equals(transaction.direction()) || reference.isEmpty()
                || !(reference.get().startsWith(paymentPrefix()) || reference.get().startsWith(verificationPrefix()))) {
            return Optional.empty();
        }
        var company = COMPANY.matcher(bankHub.companyName(transaction.companyId()));
        if (!company.matches()) {
            return Optional.empty();
        }
        UUID tenant = UUID.fromString(company.group(1));
        UUID branch = UUID.fromString(company.group(2));
        return find(tenant, branch).filter(connection -> matches(connection, transaction))
                .map(connection -> new BankHubCredit(tenant, branch, toTransfer(transaction, reference.get())));
    }

    private Optional<BranchBankHubConnection> find(UUID tenant, UUID branch) {
        return TenantContextHolder.executeForTenant(tenant, () -> {
            sqlScope.bankHub(tenant, branch);
            return connections.findByTenantIdAndBranchIdAndSandbox(tenant, branch, properties.sandbox());
        });
    }

    private BranchBankHubConnection requireConnection(UUID tenant, UUID branch) {
        requireConfigured();
        return find(tenant, branch).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.CONFLICT, "Connect a Bank Hub account for this branch first"));
    }

    private void requireConfigured() {
        if (!properties.configured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "SePay Bank Hub is not configured");
        }
    }

    private void lockBranch(UUID tenant, UUID branch) {
        branches.findForUpdateByIdAndTenantId(branch, tenant).orElseThrow(BankHubServiceImpl::branchNotFound);
    }

    private Account connectedAccount(BranchBankHubConnection connection, UUID accountId) {
        if (accountId == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Select a Bank Hub account first");
        }
        Account account = bankHub.account(accountId);
        if (!connection.getCompanyXid().equals(account.companyId()) || !usable(account)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bank Hub account is unavailable for this branch");
        }
        return account;
    }

    private static boolean usable(Account account) {
        return account.active() && account.bankBin().matches("[0-9]{6}")
                && account.accountNumber().matches("[A-Za-z0-9]{1,34}")
                && !account.accountName().isBlank() && account.accountName().length() <= 120;
    }

    private static boolean matches(BranchBankHubConnection connection, Transaction transaction) {
        return "credit".equals(transaction.direction()) && transaction.companyId().equals(connection.getCompanyXid())
                && transaction.accountId().equals(connection.getAccountXid());
    }

    private static Optional<String> reference(String content) {
        var match = REFERENCE.matcher(content);
        if (!match.find()) {
            return Optional.empty();
        }
        String value = match.group(1);
        return match.find() ? Optional.empty() : Optional.of(value);
    }

    private static VietQrTransfer toTransfer(Transaction transaction, String reference) {
        long occurred;
        try {
            String date = transaction.date();
            occurred = date.matches("[0-9]{10}") ? Instant.ofEpochSecond(Long.parseLong(date)).toEpochMilli()
                    : LocalDateTime.parse(date.replace(' ', 'T')).atZone(BANK_ZONE).toInstant().toEpochMilli();
        } catch (DateTimeParseException ex) {
            try {
                occurred = Instant.parse(transaction.date()).toEpochMilli();
            } catch (DateTimeParseException invalidDate) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid Bank Hub transaction date");
            }
        }
        if (transaction.amount() <= 0 || transaction.id().isBlank() || transaction.id().length() > 128
                || !transaction.accountNumber().matches("[A-Za-z0-9]{1,34}")) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Incomplete Bank Hub transaction");
        }
        return new VietQrTransfer(reference, transaction.accountNumber(), transaction.amount(), "C", transaction.id(),
                transaction.id(), occurred);
    }

    private static ResponseStatusException branchNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Branch not found");
    }
}
