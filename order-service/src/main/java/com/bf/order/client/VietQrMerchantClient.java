package com.bf.order.client;

import com.bf.common.dto.ApiResponse;
import com.bf.common.dto.request.VietQrGenerationRequest;
import com.bf.common.dto.request.VietQrLookupRequest;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrCode;
import com.bf.common.security.VietQrCredentials;
import com.bf.order.domain.OrderFailure;
import com.bf.order.security.TenantBranchScope;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
public class VietQrMerchantClient {
    private static final String PATH = "/internal/v1/vietqr/{tenant}/{branch}";

    private final RestClient http;

    private final String secret;

    public VietQrMerchantClient(
            @Value("${AUTH_SERVICE_URL:http://auth-service:8083}") String baseUrl,
            @Value("${VIETQR_AUTH_INTERNAL_SECRET:}") String secret) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2000);
        factory.setReadTimeout(9000);
        this.http = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        this.secret = secret;
    }

    public VietQrCode generate(TenantBranchScope scope, VietQrGenerationRequest request) {
        try {
            var result = post(scope, "/generate").body(request).retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<VietQrCode>>() {});
            if (result == null || !result.success() || result.data() == null) {
                throw unavailable();
            }
            return result.data();
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 409) {
                throw OrderFailure.conflict("VIETQR_CONFIGURATION_UNAVAILABLE");
            }
            throw unavailable();
        } catch (RestClientException failure) {
            throw unavailable();
        }
    }

    public void confirmVerification(TenantBranchScope scope, VietQrTransfer transfer) {
        try {
            post(scope, "/confirm-verification").body(transfer).retrieve().toBodilessEntity();
        } catch (RestClientResponseException failure) {
            if (failure.getStatusCode().value() == 409) {
                throw OrderFailure.conflict("VIETQR_VERIFICATION_MISMATCH");
            }
            throw unavailable();
        } catch (RestClientException failure) {
            throw unavailable();
        }
    }

    public List<VietQrTransfer> lookup(TenantBranchScope scope, VietQrLookupRequest request) {
        try {
            var result = post(scope, "/lookup").body(request).retrieve()
                    .body(new ParameterizedTypeReference<ApiResponse<List<VietQrTransfer>>>() {});
            if (result == null || !result.success() || result.data() == null) {
                throw unavailable();
            }
            return result.data();
        } catch (RestClientException failure) {
            throw unavailable();
        }
    }

    private RestClient.RequestBodySpec post(TenantBranchScope scope, String operation) {
        if (secret.isBlank()) {
            throw unavailable();
        }
        return http.post().uri(PATH + operation, scope.tenantId(), scope.branchId())
                .header(VietQrCredentials.AUTH_INTERNAL, secret);
    }

    private static OrderFailure unavailable() {
        return new OrderFailure(503, "VIETQR_PROVIDER_UNAVAILABLE");
    }
}
