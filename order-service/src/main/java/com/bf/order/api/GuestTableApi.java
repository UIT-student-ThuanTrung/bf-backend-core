package com.bf.order.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class GuestTableApi {
    private GuestTableApi() {}

    public record GuestOption(@NotNull UUID id, @NotBlank @Size(max = 150) String name, long delta) {}

    public record GuestGroup(@NotBlank @Size(max = 150) String name, @Min(0) int minimum,
            @Min(0) int maximum, @NotNull @Size(max = 100) List<@NotNull @Valid GuestOption> options) {}

    public record GuestDish(@NotNull UUID variant, @NotBlank @Size(max = 200) String name,
            @Min(1) long price, @NotNull @Size(max = 25) List<@NotNull @Valid GuestGroup> groups) {}

    public record GuestMenu(@NotNull UUID tableId, @NotNull UUID shiftId,
            @NotEmpty @Size(max = 300) List<@NotNull @Valid GuestDish> dishes) {}

    public record GuestLine(@NotNull UUID variant, @Min(1) @Max(99) int quantity,
            @NotNull @Size(max = 100) List<@NotNull UUID> options) {}

    public record GuestRequest(@NotNull UUID invite, @NotNull UUID device,
            @Size(min = 1, max = 30) List<@NotNull @Valid GuestLine> lines, boolean requestQr) {}

    public record GuestInvitation(UUID invite, UUID orderId, Instant deadline) {}

    public record GuestView(String table, List<GuestDish> dishes, String state, Long total,
            String qr, Instant deadline) {}
}
