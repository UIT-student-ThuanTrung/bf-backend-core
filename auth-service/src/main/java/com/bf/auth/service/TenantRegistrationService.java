package com.bf.auth.service;

import com.bf.auth.dto.request.CreateStoreRequest;
import com.bf.common.exception.UnauthorizedException;
import com.bf.auth.dto.request.RegisterAccountRequest;
import com.bf.auth.dto.response.CreateStoreResponse;
import com.bf.auth.dto.response.RegisterAccountResponse;

public interface TenantRegistrationService {

    /**
     * Step 1: Register owner personal account (KiotViet style)
     */
    RegisterAccountResponse registerAccount(RegisterAccountRequest request);

    /**
     * Step 2: Create store / tenant and associate with registered owner account
     */
    CreateStoreResponse createStore(CreateStoreRequest request, String proof);

    /** Legacy internal callers also fail closed; this is never an authorization fallback. */
    default CreateStoreResponse createStore(CreateStoreRequest request) {
        throw new UnauthorizedException("Registration proof required");
    }
}
