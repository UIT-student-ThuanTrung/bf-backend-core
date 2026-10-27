package com.bf.auth.dto.response;

public record Setup2FaResponse(
        String secret,
        String qrCodeUri
) {}

