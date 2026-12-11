package com.bf.auth.config;

import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class VietQrCallbackPasswords {
    private final Map<String, String> credentials;

    public VietQrCallbackPasswords(@Value("#{${auth.vietqr.callback-passwords:{:}}}") Map<String, String> credentials) {
        this.credentials = Map.copyOf(credentials);
    }

    public String require(UUID tenant, UUID branch) {
        String password = credentials.get(tenant + ":" + branch);
        if (password == null || password.length() < 24) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "VietQR callback connection is not provisioned");
        }
        return password;
    }
}
