package com.bf.auth.entity.enums;

public enum UserStatus {
    PENDING_STORE, // Account created, awaiting store creation
    ACTIVE,        // Fully active with store assigned
    INACTIVE,      // Temporarily inactive
    LOCKED         // Locked account
}
