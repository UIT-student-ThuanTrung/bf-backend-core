package com.bf.auth.service;

import com.bf.auth.dto.response.BankHubAccountResponse;
import com.bf.auth.dto.response.BankHubLinkResponse;
import com.bf.auth.dto.response.PaymentSettingsResponse;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.BankHubCredit;
import com.bf.common.dto.response.VietQrCode;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BankHubService {
    BankHubLinkResponse start(UUID branch);

    List<BankHubAccountResponse> accounts(UUID branch);

    PaymentSettingsResponse select(UUID branch, UUID account);

    boolean selected(UUID tenant, UUID branch);

    String paymentPrefix();

    String verificationPrefix();

    VietQrCode generate(UUID tenant, UUID branch, String bin, String account, String reference, long amount);

    List<VietQrTransfer> lookup(UUID tenant, UUID branch, String account, String reference);

    Optional<BankHubCredit> authenticateCredit(String authorization, String direction, String transactionId);
}
