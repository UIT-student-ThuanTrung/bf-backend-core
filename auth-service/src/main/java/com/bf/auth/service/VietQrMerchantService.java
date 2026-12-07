package com.bf.auth.service;

import com.bf.auth.dto.response.VietQrVerificationResponse;
import com.bf.common.dto.request.VietQrGenerationRequest;
import com.bf.common.dto.request.VietQrLookupRequest;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrCode;
import com.bf.common.dto.response.VietQrToken;
import java.util.UUID;
import java.util.List;

public interface VietQrMerchantService {
    VietQrVerificationResponse startVerification(UUID tenant, UUID branch, UUID actor);

    VietQrCode generate(UUID tenant, UUID branch, VietQrGenerationRequest request);

    List<VietQrTransfer> lookup(UUID tenant, UUID branch, VietQrLookupRequest request);

    VietQrToken issueToken(UUID tenant, UUID branch, String authorization);

    void verifyToken(UUID tenant, UUID branch, String authorization);

    void confirmVerification(UUID tenant, UUID branch, VietQrTransfer transfer);
}
