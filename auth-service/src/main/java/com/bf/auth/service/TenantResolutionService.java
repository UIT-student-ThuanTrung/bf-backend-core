package com.bf.auth.service;

import com.bf.auth.dto.request.ResolveTenantRequest;
import com.bf.auth.dto.response.TenantInfoResponse;

public interface TenantResolutionService {

    TenantInfoResponse resolveTenant(ResolveTenantRequest request);
}
