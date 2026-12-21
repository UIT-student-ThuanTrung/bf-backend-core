package com.bf.auth.dto.request;

import java.util.UUID;

public record SwitchRequest(UUID approverId, String pin) {
    @Override
    public String toString() {
        return "SwitchRequest[redacted]";
    }
}
