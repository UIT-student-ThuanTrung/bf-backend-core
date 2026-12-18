package com.bf.gateway.service.impl;

import com.bf.common.dto.ApiResponse;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.BankHubCredit;
import com.bf.common.dto.response.VietQrToken;
import com.bf.common.dto.response.VietQrTransferOutcome;
import com.bf.common.security.VietQrCredentials;
import com.bf.gateway.dto.response.VietQrCallbackResponse;
import com.bf.gateway.ratelimit.RedisTokenBucketRateLimiter;
import com.bf.gateway.service.VietQrGatewayService;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

@Service
public class VietQrGatewayServiceImpl implements VietQrGatewayService {
    private static final String AUTH_PATH = "/internal/v1/vietqr/{tenant}/{branch}";

    private static final Duration INTERNAL_TIMEOUT = Duration.ofSeconds(12);

    private final WebClient auth;

    private final WebClient order;

    private final String authSecret;

    private final String forwardSecret;

    private final String gatewaySecret;

    private final RedisTokenBucketRateLimiter limiter;

    public VietQrGatewayServiceImpl(RedisTokenBucketRateLimiter limiter,
            @Value("${AUTH_SERVICE_URL:http://localhost:8083}") String authUrl,
            @Value("${ORDER_SERVICE_URL:http://localhost:8082}") String orderUrl,
            @Value("${VIETQR_AUTH_INTERNAL_SECRET:}") String authSecret,
            @Value("${VIETQR_CALLBACK_FORWARD_SECRET:}") String forwardSecret,
            @Value("${gateway.internal-secret}") String gatewaySecret) {
        this.auth = client(authUrl);
        this.order = client(orderUrl);
        this.authSecret = authSecret;
        this.forwardSecret = forwardSecret;
        this.gatewaySecret = gatewaySecret;
        this.limiter = limiter;
    }

    @Override
    public Mono<VietQrToken> token(UUID tenant, UUID branch, String authorization, String clientAddress) {
        requireEnabled();
        if (!authorization.startsWith("Basic ") || authorization.length() > 1024) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        return limiter.isAllowed("vietqr-token:" + clientAddress).flatMap(result -> {
            if (!result.isAllowed()) {
                return Mono.error(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS));
            }
            return postAuth(tenant, branch, "/issue", authorization)
                    .retrieve().bodyToMono(new ParameterizedTypeReference<ApiResponse<VietQrToken>>() {})
                    .map(VietQrGatewayServiceImpl::data);
        }).timeout(INTERNAL_TIMEOUT).onErrorMap(VietQrGatewayServiceImpl::translate);
    }

    @Override
    public Mono<VietQrCallbackResponse> receive(UUID tenant, UUID branch, String authorization, VietQrTransfer transfer) {
        requireEnabled();
        if (!authorization.startsWith("Bearer ") || authorization.length() > 160) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (transfer.reference() != null && transfer.reference().matches("[STUWJK][A-Z0-9]{12}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Payment reference belongs to another provider");
        }
        return postAuth(tenant, branch, "/validate", authorization).retrieve()
                .bodyToMono(new ParameterizedTypeReference<ApiResponse<Void>>() {})
                .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE)))
                .flatMap(verified -> {
                    if (!verified.success()) {
                        return Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
                    }
                    return forward(tenant, branch, transfer)
                            .map(result -> new VietQrCallbackResponse(false,
                                    Map.of("reftransactionid", result.transactionId())));
                }).timeout(INTERNAL_TIMEOUT).onErrorMap(VietQrGatewayServiceImpl::translate);
    }

    @Override
    public Mono<Void> receiveSepay(UUID tenant, UUID branch, String timestamp, String signature, byte[] body) {
        requireEnabled();
        if (body.length > 16384) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        }
        return auth.post().uri(AUTH_PATH + "/sepay-webhook", tenant, branch)
                .header(VietQrCredentials.AUTH_INTERNAL, authSecret)
                .header("X-SePay-Timestamp", timestamp)
                .header("X-SePay-Signature", signature)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body).retrieve()
                .bodyToMono(new ParameterizedTypeReference<ApiResponse<VietQrTransfer>>() {})
                .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE)))
                .flatMap(verified -> {
                    if (!verified.success()) {
                        return Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
                    }
                    if (verified.data() == null) {
                        return Mono.empty();
                    }
                    return forward(tenant, branch, verified.data());
                }).then().timeout(INTERNAL_TIMEOUT).onErrorMap(VietQrGatewayServiceImpl::translate);
    }

    @Override
    public Mono<Void> receiveBankHub(String authorization, byte[] body) {
        requireEnabled();
        if (body.length > 16384) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        }
        return auth.post().uri("/internal/v1/bank-hub/ipn")
                .header(VietQrCredentials.AUTH_INTERNAL, authSecret)
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).retrieve()
                .bodyToMono(new ParameterizedTypeReference<ApiResponse<BankHubCredit>>() {})
                .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE)))
                .flatMap(verified -> {
                    if (!verified.success()) {
                        return Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
                    }
                    var credit = verified.data();
                    return credit == null ? Mono.empty() : forward(credit.tenant(), credit.branch(), credit.transfer());
                }).then().timeout(INTERNAL_TIMEOUT).onErrorMap(VietQrGatewayServiceImpl::translate);
    }

    private Mono<VietQrTransferOutcome> forward(UUID tenant, UUID branch, VietQrTransfer transfer) {
        return order.post().uri("/internal/v1/orders/vietqr/receive")
                .header("X-Internal-Secret", gatewaySecret)
                .header(VietQrCredentials.CALLBACK_INTERNAL, forwardSecret)
                .header("X-Tenant-Id", tenant.toString())
                .header("X-Branch-Id", branch.toString())
                .bodyValue(transfer).retrieve()
                .bodyToMono(new ParameterizedTypeReference<ApiResponse<VietQrTransferOutcome>>() {})
                .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE)))
                .map(VietQrGatewayServiceImpl::data);
    }

    private WebClient.RequestBodySpec postAuth(UUID tenant, UUID branch, String action, String authorization) {
        return auth.post().uri(AUTH_PATH + action, tenant, branch)
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .header(VietQrCredentials.AUTH_INTERNAL, authSecret);
    }

    private static WebClient client(String baseUrl) {
        return WebClient.builder().baseUrl(baseUrl)
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(16_384)).build();
    }

    private void requireEnabled() {
        if (authSecret.isBlank() || forwardSecret.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "VietQR callback is not configured");
        }
    }

    private static <T> T data(ApiResponse<T> response) {
        if (!response.success() || response.data() == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        return response.data();
    }

    private static Throwable translate(Throwable failure) {
        if (failure instanceof WebClientResponseException upstream) {
            if (upstream.getStatusCode().is4xxClientError()) {
                return new ResponseStatusException(upstream.getStatusCode(), "VietQR request rejected");
            }
            return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "VietQR upstream unavailable");
        }
        if (failure instanceof TimeoutException || failure instanceof WebClientRequestException) {
            return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "VietQR upstream unavailable");
        }
        return failure;
    }
}
