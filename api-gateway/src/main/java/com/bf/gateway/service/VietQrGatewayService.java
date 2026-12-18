package com.bf.gateway.service;

import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrToken;
import com.bf.gateway.dto.response.VietQrCallbackResponse;
import java.util.UUID;
import reactor.core.publisher.Mono;

public interface VietQrGatewayService {
    Mono<VietQrToken> token(UUID tenant, UUID branch, String authorization, String clientAddress);

    Mono<VietQrCallbackResponse> receive(UUID tenant, UUID branch, String authorization, VietQrTransfer transfer);

    Mono<Void> receiveSepay(UUID tenant, UUID branch, String timestamp, String signature, byte[] body);

    Mono<Void> receiveBankHub(String authorization, byte[] body);
}
