package com.bf.common.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;

public record VietQrToken(
        @JsonProperty("access_token") String accessToken,
        @JsonProperty("token_type") String tokenType,
        @JsonProperty("expires_in") int expiresIn
) {}
