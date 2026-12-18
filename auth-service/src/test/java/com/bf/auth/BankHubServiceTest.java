package com.bf.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bf.auth.client.BankHubClient;
import com.bf.auth.client.BankHubClient.Account;
import com.bf.auth.client.BankHubClient.Transaction;
import com.bf.auth.client.SepayClient;
import com.bf.auth.config.BankHubProperties;
import com.bf.auth.entity.BranchBankHubConnection;
import com.bf.auth.repository.BranchBankHubConnectionRepository;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.service.AuthSqlScope;
import com.bf.auth.service.BranchPaymentReader;
import com.bf.auth.service.PaymentSettingsService;
import com.bf.auth.service.impl.BankHubServiceImpl;
import com.bf.common.multitenancy.TenantContextHolder;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class BankHubServiceTest {
    private static final UUID TENANT = UUID.randomUUID();

    private static final UUID BRANCH = UUID.randomUUID();

    private static final UUID COMPANY = UUID.randomUUID();

    private static final UUID ACCOUNT = UUID.randomUUID();

    private static final String KEY = "test-only-bank-hub-ipn-credential";

    private final BranchBankHubConnectionRepository connections = mock(BranchBankHubConnectionRepository.class);

    private final BankHubClient provider = mock(BankHubClient.class);

    private final BankHubServiceImpl service = new BankHubServiceImpl(
            new BankHubProperties("fixture", "fixture", KEY, true, 1_000_000), mock(BranchRepository.class),
            connections, mock(AuthSqlScope.class), provider, new SepayClient(), mock(PaymentSettingsService.class),
            mock(BranchPaymentReader.class));

    @Test
    void routesOnlyAnAuthoritativeCreditForTheSelectedBranchAndEnvironment() {
        assertThatThrownBy(() -> service.authenticateCredit("Apikey wrong", "credit", "tx-1"))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(provider, connections);

        var selected = new BranchBankHubConnection(TENANT, BRANCH, COMPANY, true);
        selected.setAccountXid(ACCOUNT);
        when(connections.findByTenantIdAndBranchIdAndSandbox(TENANT, BRANCH, true)).thenReturn(Optional.of(selected));
        when(provider.companyName(COMPANY)).thenReturn("BF " + TENANT + " " + BRANCH);
        when(provider.transaction("tx-1")).thenReturn(transaction(ACCOUNT, "SEVQR J123456789012"));

        var credit = service.authenticateCredit("Apikey " + KEY, "credit", "tx-1").orElseThrow();
        assertThat(credit.tenant()).isEqualTo(TENANT);
        assertThat(credit.branch()).isEqualTo(BRANCH);
        assertThat(credit.transfer().amount()).isEqualTo(1000L);
        assertThat(credit.transfer().bankReference()).isEqualTo("tx-1");
        assertThat(TenantContextHolder.getTenantId()).isNull();

        when(provider.transaction("tx-1")).thenReturn(transaction(UUID.randomUUID(), "SEVQR J123456789012"));
        assertThat(service.authenticateCredit("Apikey " + KEY, "credit", "tx-1")).isEmpty();
        when(provider.transaction("tx-1")).thenReturn(transaction(ACCOUNT, "SEVQR U123456789012"));
        assertThat(service.authenticateCredit("Apikey " + KEY, "credit", "tx-1")).isEmpty();
    }

    @Test
    void buildsQrFromTheLinkedAccountAndRejectsAccountChanges() {
        var selected = new BranchBankHubConnection(TENANT, BRANCH, COMPANY, true);
        selected.setAccountXid(ACCOUNT);
        when(connections.findByTenantIdAndBranchIdAndSandbox(TENANT, BRANCH, true)).thenReturn(Optional.of(selected));
        when(provider.account(ACCOUNT)).thenReturn(new Account(ACCOUNT, COMPANY, "970415", "VietinBank",
                "00123456", "Chu cua hang", true));

        var code = service.generate(TENANT, BRANCH, "970415", "00123456", "K123456789012", 1000);
        assertThat(code.qrCode()).contains("acc=00123456", "des=SEVQR%20K123456789012");
        assertThatThrownBy(() -> service.generate(TENANT, BRANCH, "970415", "009999", "K123456789012", 1000))
                .isInstanceOf(ResponseStatusException.class);
    }

    private static Transaction transaction(UUID account, String content) {
        return new Transaction("tx-1", COMPANY, account, "00123456", "credit", "2026-12-18 11:00:00",
                1000, content, "BANK-REF");
    }
}
