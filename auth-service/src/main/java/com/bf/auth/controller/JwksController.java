package com.bf.auth.controller;

import com.bf.auth.config.RsaKeyProvider;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequiredArgsConstructor
@Tag(name = "JWKS", description = "JSON Web Key Set endpoint for public key discovery and JWT verification")
public class JwksController {

    private final RsaKeyProvider rsaKeyProvider;

    @Operation(summary = "Get JWKS public keys", description = "Returns JSON Web Key Set (JWKS) containing RSA public keys used to verify RS256 JWT tokens")
    @GetMapping(value = {"/api/v1/auth/.well-known/jwks.json", "/.well-known/jwks.json"}, produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> getJwks() {
        return rsaKeyProvider.getJwkSet().toJSONObject();
    }
}

