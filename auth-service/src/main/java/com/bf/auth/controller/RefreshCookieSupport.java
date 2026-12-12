package com.bf.auth.controller;

import org.springframework.http.ResponseCookie;

import java.time.Duration;
import java.time.Instant;

/**
 * Helper for issuing and clearing the HttpOnly refresh-token cookie scoped to /api/v1/auth.
 */
public final class RefreshCookieSupport {

    public static final String COOKIE_NAME = "bf_refresh_token";
    public static final String COOKIE_PATH = "/api/v1/auth";
    private static final long DEFAULT_MAX_AGE_SECONDS = 28800L;

    private RefreshCookieSupport() {}

    public static ResponseCookie buildRefreshCookie(String refreshToken, Instant expiresAt) {
        long maxAge =
                expiresAt == null
                        ? DEFAULT_MAX_AGE_SECONDS
                        : Math.max(0L, Duration.between(Instant.now(), expiresAt).getSeconds());
        return ResponseCookie.from(COOKIE_NAME, refreshToken)
                .httpOnly(true)
                .secure(true)
                .sameSite("Lax")
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build();
    }

    public static ResponseCookie buildClearCookie() {
        return ResponseCookie.from(COOKIE_NAME, "")
                .httpOnly(true)
                .secure(true)
                .sameSite("Lax")
                .path(COOKIE_PATH)
                .maxAge(0L)
                .build();
    }
}
