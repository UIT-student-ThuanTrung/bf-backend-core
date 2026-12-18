package com.bf.auth.service.impl;

import com.bf.auth.client.VietQrClient;
import com.bf.auth.config.VietQrCallbackPasswords;
import com.bf.auth.dto.response.VietQrVerificationResponse;
import com.bf.auth.entity.BranchPaymentSettings;
import com.bf.auth.repository.BranchPaymentSettingsRepository;
import com.bf.auth.service.BranchPaymentReader;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.service.BankHubService;
import com.bf.auth.service.PaymentWebhookSecretProtection;
import com.bf.auth.service.SepayService;
import com.bf.auth.service.VietQrMerchantService;
import com.bf.common.dto.request.VietQrGenerationRequest;
import com.bf.common.dto.request.VietQrLookupRequest;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrCode;
import com.bf.common.dto.response.VietQrToken;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.payment.VietQrReference;
import com.bf.common.security.VietQrCredentials;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
public class VietQrMerchantServiceImpl implements VietQrMerchantService {
    private static final long VERIFY_AMOUNT = 1000;

    private static final long VERIFY_SECONDS = 600;

    private static final int TOKEN_SECONDS = 300;

    private final BranchRepository branches;

    private final BranchPaymentSettingsRepository settingsRepository;
    private final BranchPaymentReader paymentReader;

    private final PaymentWebhookSecretProtection secrets;

    private final VietQrClient provider;

    private final VietQrCallbackPasswords callbackPasswords;

    private final SepayService sepay;

    private final BankHubService bankHub;

    @Override
    @Transactional
    public VietQrVerificationResponse startVerification(UUID tenant, UUID branch, UUID actor) {
        lockBranch(tenant, branch);
        var connection = sepay.connection(tenant, branch);
        boolean bankHubSelected = bankHub.selected(tenant, branch);
        if (connection.isEmpty() && !bankHubSelected) {
            callbackPasswords.require(tenant, branch);
        }
        BranchPaymentSettings settings = settings(tenant, branch);
        if (settings.getBankBin() == null || settings.getAccountNumber() == null
                || settings.getAccountName() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Configure the VietQR receiving account");
        }
        if (settings.getWebhookSecretCiphertext() == null) {
            settings.setWebhookSecretCiphertext(secrets.generateEncryptedSecret(tenant, branch));
        }
        String reference = VietQrReference.newVerification();
        VietQrCode qr;
        if (bankHubSelected) {
            reference = bankHub.verificationPrefix() + reference.substring(1);
            qr = bankHub.generate(tenant, branch, settings.getBankBin(), settings.getAccountNumber(), reference,
                    VERIFY_AMOUNT);
            settings.setVietQrEnabled(false);
            settings.setVietQrVerifiedAt(null);
        } else if (connection.isPresent()) {
            reference = "T" + reference.substring(1);
            qr = sepay.generate(connection.get(), settings.getBankBin(), settings.getAccountNumber(), reference,
                    VERIFY_AMOUNT);
            settings.setVietQrEnabled(false);
            settings.setVietQrVerifiedAt(null);
        } else {
            qr = generate(settings, new VietQrGenerationRequest(reference, VERIFY_AMOUNT));
        }
        Instant start = Instant.now();
        settings.setVietQrVerificationReference(reference);
        settings.setVietQrVerificationStartedAt(start);
        settings.setVietQrVerificationAccount(qr.callbackAccount());
        settings.setVietQrVerificationActor(actor);
        settings.setVietQrVerificationTransaction(null);
        return new VietQrVerificationResponse(reference, VERIFY_AMOUNT, qr.qrCode(), start.plusSeconds(VERIFY_SECONDS));
    }

    @Override
    public VietQrCode generate(UUID tenant, UUID branch, VietQrGenerationRequest request) {
        var settings = settings(tenant, branch);
        if (!request.reference().startsWith("P") || !settings.isVietQrEnabled() || settings.getVietQrVerifiedAt() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "VietQR is not enabled and verified");
        }
        if (bankHub.selected(tenant, branch)) {
            if (settings.getVietQrVerificationReference() == null
                    || !settings.getVietQrVerificationReference().startsWith(bankHub.verificationPrefix())
                    || settings.getVietQrVerificationTransaction() == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Verify this Bank Hub account first");
            }
            return bankHub.generate(tenant, branch, settings.getBankBin(), settings.getAccountNumber(),
                    bankHub.paymentPrefix() + request.reference().substring(1), request.amount());
        }
        var connection = sepay.connection(tenant, branch);
        if (connection.isPresent()) {
            if (settings.getVietQrVerificationReference() == null
                    || !settings.getVietQrVerificationReference().startsWith("T")
                    || settings.getVietQrVerificationTransaction() == null) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Verify the SePay receiving account first");
            }
            return sepay.generate(connection.get(), settings.getBankBin(), settings.getAccountNumber(),
                    "S" + request.reference().substring(1), request.amount());
        }
        callbackPasswords.require(tenant, branch);
        return generate(settings, request);
    }

    @Override
    public List<VietQrTransfer> lookup(UUID tenant, UUID branch, VietQrLookupRequest request) {
        var settings = settings(tenant, branch);
        if (!request.bankAccount().equals(settings.getAccountNumber()) || settings.getVietQrVerifiedAt() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "VietQR receiving account has changed");
        }
        if (request.reference().startsWith("S")) {
            return sepay.lookup(tenant, branch, settings.getBankBin(), request.bankAccount(), request.reference());
        }
        if (request.reference().matches("[UJ][A-Z0-9]{12}")) {
            return bankHub.lookup(tenant, branch, request.bankAccount(), request.reference());
        }
        return provider.lookup(request.bankAccount(), request.reference());
    }

    @Override
    public VietQrToken issueToken(UUID tenant, UUID branch, String authorization) {
        if (!authorization.startsWith("Basic ") || authorization.length() > 1024) {
            throw unauthorized();
        }
        String supplied;
        try {
            supplied = new String(Base64.getDecoder().decode(authorization.substring(6)), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            throw unauthorized();
        }
        String password = callbackPasswords.require(tenant, branch);
        if (!VietQrCredentials.matches(branch + ":" + password, supplied)) {
            throw unauthorized();
        }
        String claims = Instant.now().plusSeconds(TOKEN_SECONDS).getEpochSecond() + "." + UUID.randomUUID();
        return new VietQrToken(claims + "." + sign(tenant, branch, password, claims),
                "Bearer", TOKEN_SECONDS);
    }

    @Override
    public void verifyToken(UUID tenant, UUID branch, String authorization) {
        if (!authorization.startsWith("Bearer ") || authorization.length() > 160) {
            throw unauthorized();
        }
        String[] parts = authorization.substring(7).split("\\.", -1);
        if (parts.length != 3 || !parts[0].matches("[0-9]{1,12}")
                || !parts[1].matches("[a-f0-9-]{36}") || !parts[2].matches("[A-Za-z0-9_-]{43}")) {
            throw unauthorized();
        }
        long seconds = Long.parseLong(parts[0]) - Instant.now().getEpochSecond();
        if (seconds <= 0 || seconds > TOKEN_SECONDS || !VietQrCredentials.matches(
                sign(tenant, branch, callbackPasswords.require(tenant, branch), parts[0] + "." + parts[1]), parts[2])) {
            throw unauthorized();
        }
    }

    @Override
    @Transactional
    public void confirmVerification(UUID tenant, UUID branch, VietQrTransfer transfer) {
        lockBranch(tenant, branch);
        var settings = settings(tenant, branch);
        Instant start = settings.getVietQrVerificationStartedAt();
        Instant received = Instant.ofEpochMilli(transfer.transactionTime());
        if (start == null || !settings.getVietQrVerificationReference().equals(transfer.reference())
                || !"C".equals(transfer.transType()) || transfer.amount() != VERIFY_AMOUNT
                || !(transfer.account().equals(settings.getAccountNumber())
                    || transfer.account().equals(settings.getVietQrVerificationAccount()))
                || received.isBefore(start.truncatedTo(ChronoUnit.SECONDS))
                || received.isAfter(start.plusSeconds(VERIFY_SECONDS)) || received.isAfter(Instant.now().plusSeconds(30))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "VietQR verification transfer does not match");
        }
        if (transfer.transactionId().equals(settings.getVietQrVerificationTransaction())) {
            return;
        }
        Instant now = Instant.now();
        if (settings.getVietQrVerificationTransaction() != null || !now.isBefore(start.plusSeconds(VERIFY_SECONDS))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "VietQR verification session is closed");
        }
        settings.setVietQrVerificationTransaction(transfer.transactionId());
        settings.setVietQrVerifiedAt(now);
        settings.setUpdatedAt(now);
        settingsRepository.insertAudit(tenant, branch, settings.getVietQrVerificationActor(), "vietQrVerifiedAt", now);
    }

    private void lockBranch(UUID tenant, UUID branch) {
        TenantContextHolder.executeForTenant(tenant, () -> branches.findForUpdateByIdAndTenantId(branch, tenant))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Branch not found"));
    }

    private BranchPaymentSettings settings(UUID tenant, UUID branch) {
        return TenantContextHolder.executeForTenant(tenant, () ->
                paymentReader.read(tenant, branch))
                .orElseThrow(VietQrMerchantServiceImpl::unauthorized);
    }

    private VietQrCode generate(BranchPaymentSettings settings, VietQrGenerationRequest request) {
        if (settings.getBankBin() == null || settings.getAccountNumber() == null || settings.getAccountName() == null
                || settings.getWebhookSecretCiphertext() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "VietQR receiving account setup is incomplete");
        }
        return provider.generate(settings.getBankBin(), settings.getAccountNumber(), settings.getAccountName(), request);
    }

    private String ciphertext(UUID tenant, UUID branch) {
        String ciphertext = settings(tenant, branch).getWebhookSecretCiphertext();
        if (ciphertext == null) {
            throw unauthorized();
        }
        return ciphertext;
    }

    private String sign(UUID tenant, UUID branch, String password, String claims) {
        return secrets.signCallback(tenant, branch, ciphertext(tenant, branch) + ":" + password, claims);
    }

    private static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid VietQR credential");
    }
}
