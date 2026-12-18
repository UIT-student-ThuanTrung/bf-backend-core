package com.bf.auth.service.impl;

import com.bf.auth.dto.request.UpdatePaymentSettingsRequest;
import com.bf.auth.dto.response.PaymentSettingsResponse;
import com.bf.auth.entity.BranchPaymentSettings;
import com.bf.auth.repository.BranchPaymentSettingsRepository;
import com.bf.auth.service.BranchPaymentReader;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.service.PaymentSettingsService;
import com.bf.auth.service.PaymentWebhookSecretProtection;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PaymentSettingsServiceImpl implements PaymentSettingsService {

    private final BranchRepository branches;

    private final BranchPaymentSettingsRepository settingsRepository;
    private final BranchPaymentReader paymentReader;

    private final PaymentWebhookSecretProtection secretProtection;

    @Override
    @Transactional(readOnly = true)
    public PaymentSettingsResponse get(UUID branchId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        branches.findByIdAndTenantId(branchId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Branch not found"));
        return toResponse(loadSettings(tenantId, branchId));
    }

    @Override
    @Transactional
    public PaymentSettingsResponse update(UUID branchId, UpdatePaymentSettingsRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        UUID actorId = authenticatedActorId();
        validateAccount(request);

        // Lock even before the first configuration exists, so concurrent writes share the same branch lock.
        branches.findForUpdateByIdAndTenantId(branchId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Branch not found"));

        BranchPaymentSettings settings = loadSettings(tenantId, branchId);
        PaymentSettingsResponse before = toResponse(settings);
        String previousCiphertext = settings.getWebhookSecretCiphertext();
        String ciphertext = resolveCiphertext(settings, request);
        boolean secretChanged = !Objects.equals(previousCiphertext, ciphertext);
        boolean accountChanged = !Objects.equals(before.bankBin(), request.bankBin())
                || !Objects.equals(before.accountNumber(), request.accountNumber())
                || !Objects.equals(before.accountName(), request.accountName());
        if (accountChanged || secretChanged) {
            settings.setVietQrVerifiedAt(null);
            settings.setVietQrVerificationReference(null);
            settings.setVietQrVerificationStartedAt(null);
            settings.setVietQrVerificationAmount(null);
            settings.setVietQrVerificationAccount(null);
            settings.setVietQrVerificationActor(null);
            settings.setVietQrVerificationTransaction(null);
        }
        if (request.vietQrEnabled() && settings.getVietQrVerifiedAt() == null) {
            throw new BadRequestException("Verify VietQR with a test transaction before enabling it");
        }

        settings.setCashEnabled(request.cashEnabled());
        settings.setVietQrEnabled(request.vietQrEnabled());
        settings.setCardEnabled(request.cardEnabled());
        settings.setWalletEnabled(request.walletEnabled());
        settings.setVatRate(request.vatRate().setScale(2));
        settings.setBankBin(request.bankBin());
        settings.setAccountNumber(request.accountNumber());
        settings.setAccountName(request.accountName());
        settings.setWebhookSecretCiphertext(ciphertext);

        List<String> changes = changedFields(before, toResponse(settings), secretChanged);
        if (!changes.isEmpty()) {
            Instant now = Instant.now();
            settings.setUpdatedAt(now);
            settingsRepository.save(settings);
            settingsRepository.insertAudit(tenantId, branchId, actorId, String.join(",", changes), now);
        }
        return toResponse(settings);
    }

    private BranchPaymentSettings loadSettings(UUID tenantId, UUID branchId) {
        return paymentReader.read(tenantId, branchId)
                .orElseGet(() -> new BranchPaymentSettings(tenantId, branchId));
    }

    private UUID authenticatedActorId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            throw new AccessDeniedException("Authenticated owner is required");
        }
        try {
            return UUID.fromString(authentication.getName());
        } catch (IllegalArgumentException ex) {
            throw new AccessDeniedException("Authenticated owner is required");
        }
    }

    private void validateAccount(UpdatePaymentSettingsRequest request) {
        boolean hasAccountFields = request.bankBin() != null || request.accountNumber() != null
                || request.accountName() != null;
        boolean hasCompleteAccount = request.bankBin() != null && request.accountNumber() != null
                && request.accountName() != null && !request.accountName().isBlank();
        if (hasAccountFields && !hasCompleteAccount) {
            throw new BadRequestException("Provide the bank BIN, account number and account name together");
        }
        if (request.webhookSecret() != null && (!hasCompleteAccount || request.webhookSecret().isBlank())) {
            throw new BadRequestException("A non-blank webhook secret requires a receiving account");
        }
    }

    private String resolveCiphertext(BranchPaymentSettings settings, UpdatePaymentSettingsRequest request) {
        if (request.webhookSecret() != null) {
            return secretProtection.encrypt(settings.getTenantId(), settings.getBranchId(), request.webhookSecret());
        }
        if (Objects.equals(settings.getBankBin(), request.bankBin())
                && Objects.equals(settings.getAccountNumber(), request.accountNumber())) {
            return settings.getWebhookSecretCiphertext();
        }
        return null;
    }

    private PaymentSettingsResponse toResponse(BranchPaymentSettings settings) {
        return new PaymentSettingsResponse(
                settings.getBranchId(), settings.isCashEnabled(), settings.isVietQrEnabled(),
                settings.isCardEnabled(), settings.isWalletEnabled(), settings.getVatRate(),
                settings.getBankBin(), settings.getAccountNumber(), settings.getAccountName(),
                settings.getWebhookSecretCiphertext() != null, settings.getVietQrVerifiedAt(), settings.getUpdatedAt());
    }

    private List<String> changedFields(
            PaymentSettingsResponse before, PaymentSettingsResponse after, boolean secretChanged) {
        List<String> changes = new ArrayList<>();
        addChange(changes, "cashEnabled", before.cashEnabled(), after.cashEnabled());
        addChange(changes, "vietQrEnabled", before.vietQrEnabled(), after.vietQrEnabled());
        addChange(changes, "cardEnabled", before.cardEnabled(), after.cardEnabled());
        addChange(changes, "walletEnabled", before.walletEnabled(), after.walletEnabled());
        addChange(changes, "vatRate", before.vatRate(), after.vatRate());
        addChange(changes, "bankBin", before.bankBin(), after.bankBin());
        addChange(changes, "accountNumber", before.accountNumber(), after.accountNumber());
        addChange(changes, "accountName", before.accountName(), after.accountName());
        addChange(changes, "vietQrVerifiedAt", before.vietQrVerifiedAt(), after.vietQrVerifiedAt());
        if (secretChanged) {
            changes.add("webhookSecret");
        }
        return changes;
    }

    private void addChange(List<String> changes, String field, Object previous, Object current) {
        if (!Objects.equals(previous, current)) {
            changes.add(field);
        }
    }
}
