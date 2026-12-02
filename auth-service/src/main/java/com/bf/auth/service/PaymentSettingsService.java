package com.bf.auth.service;

import com.bf.auth.dto.request.UpdatePaymentSettingsRequest;
import com.bf.auth.dto.response.PaymentSettingsResponse;

import java.util.UUID;

public interface PaymentSettingsService {

    PaymentSettingsResponse get(UUID branchId);

    PaymentSettingsResponse update(UUID branchId, UpdatePaymentSettingsRequest request);
}
