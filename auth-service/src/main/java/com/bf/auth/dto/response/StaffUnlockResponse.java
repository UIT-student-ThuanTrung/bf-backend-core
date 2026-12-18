package com.bf.auth.dto.response;

import java.util.UUID;

public record StaffUnlockResponse(UUID userId, boolean wasLocked) {}
