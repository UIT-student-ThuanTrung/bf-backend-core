package com.bf.auth.device;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class PosDeviceApi {
    private PosDeviceApi() {}

    @Schema(name = "PosDeviceRegistration")
    public record Registration(@NotNull UUID operationId, @NotBlank @Size(max = 80) String label) {}

    @Schema(name = "PosDevice")
    public record Device(
            UUID deviceId,
            UUID tenantId,
            UUID branchId,
            String label,
            String deviceType,
            String status,
            UUID registeredBy,
            Instant registeredAt,
            @Schema(
                            types = {"string", "null"},
                            format = "uuid")
                    UUID revokedBy,
            @Schema(
                            types = {"string", "null"},
                            format = "date-time")
                    Instant revokedAt) {}

    @Schema(name = "PosDeviceContext")
    public record Context(
            UUID actorId,
            UUID tenantId,
            UUID branchId,
            @Schema(description = "Null when the verified credential is not bound to a POS")
                    Device device) {}

    public record Scope(
            UUID actor,
            UUID tenant,
            UUID branch,
            String role,
            String key,
            Instant expiry,
            String token) {}

    public record Family(UUID sessionId, Instant expiry) {}
}
