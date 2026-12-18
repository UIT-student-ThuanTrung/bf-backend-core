package com.bf.auth.entity;

import com.bf.common.multitenancy.BaseTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "branch_payment_settings")
@Getter
@Setter
@NoArgsConstructor
public class BranchPaymentSettings extends BaseTenantEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, updatable = false)
    private UUID branchId;

    @Column(nullable = false)
    private boolean cashEnabled = true;

    @Column(name = "viet_qr_enabled", nullable = false)
    private boolean vietQrEnabled;

    @Column(nullable = false)
    private boolean cardEnabled;

    @Column(nullable = false)
    private boolean walletEnabled;

    @Column(precision = 5, scale = 2, nullable = false)
    private BigDecimal vatRate;

    @Column(length = 6)
    private String bankBin;

    @Column(length = 34)
    private String accountNumber;

    @Column(length = 120)
    private String accountName;

    @Column(name = "webhook_secret_ciphertext", columnDefinition = "text")
    private String webhookSecretCiphertext;

    @Column(name = "viet_qr_verified_at")
    private Instant vietQrVerifiedAt;

    @Column(name = "viet_qr_verification_reference", length = 13)
    private String vietQrVerificationReference;

    @Column(name = "viet_qr_verification_started_at")
    private Instant vietQrVerificationStartedAt;

    @Column(name = "viet_qr_verification_account", length = 34)
    private String vietQrVerificationAccount;

    @Column(name = "viet_qr_verification_actor")
    private UUID vietQrVerificationActor;

    @Column(name = "viet_qr_verification_transaction", length = 128)
    private String vietQrVerificationTransaction;

    @Column(nullable = false)
    private Instant updatedAt;

    public BranchPaymentSettings(UUID tenantId, UUID branchId) {
        setTenantId(tenantId);
        this.branchId = branchId;
    }

    public void clearVietQrVerification() {
        vietQrVerifiedAt = null;
        vietQrVerificationReference = null;
        vietQrVerificationStartedAt = null;
        vietQrVerificationAccount = null;
        vietQrVerificationActor = null;
        vietQrVerificationTransaction = null;
    }
}
