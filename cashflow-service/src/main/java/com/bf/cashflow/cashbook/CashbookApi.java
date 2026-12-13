package com.bf.cashflow.cashbook;

import com.fasterxml.jackson.annotation.JsonFormat;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Public US-52 contracts. Identity and scope come only from verified delegation. */
public final class CashbookApi {
    private CashbookApi() {}

    @Schema(name = "CashbookAttachmentInput")
    public record Image(
            @NotNull @Pattern(regexp = "image/png|image/jpeg") String contentType,
            @NotNull
                    @Schema(
                            type = "string",
                            format = "byte",
                            maxLength = 5592408,
                            minLength = 4,
                            description =
                                    "Base64 PNG/JPEG. Decoded limit 4194304 bytes; maximum 20"
                                            + " megapixels.")
                    byte[] content) {}

    @Schema(name = "ManualCashbookEntry")
    public record Manual(
            @NotNull UUID operationId,
            @NotNull @Pattern(regexp = "CASH|BANK") String fund,
            @NotNull @Pattern(regexp = "IN|OUT") String direction,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 0)
                    BigDecimal amount,
            @NotBlank @Size(max = 40) String category,
            @Schema(types = {"string", "null"}) @Size(max = 1000) String note,
            @Schema(
                            types = {"string", "null"},
                            format = "uuid")
                    UUID shiftId,
            @Schema(description = "Optional private PNG/JPEG evidence") @Valid Image attachment) {}

    @Schema(name = "ManualReversal")
    public record Reversal(
            @NotNull UUID operationId,
            @NotBlank @Size(max = 1000) String reason,
            @Schema(description = "Required OPEN drawer for CASH. Omit for BANK.") UUID shiftId) {}

    @Schema(name = "ManualReversalStatus")
    public record ReversalStatus(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean eligible,
            @Schema(types = {"string", "null"}) String originalId,
            @Schema(types = {"string", "null"}) String reversalId) {}

    @Schema(name = "CashbookEntryView")
    public record Entry(
            @JsonFormat(shape = JsonFormat.Shape.STRING)
                    @Schema(type = "string", pattern = "^[0-9]+$")
                    long entryId,
            UUID operationId,
            String sourceType,
            String fund,
            String direction,
            @JsonFormat(shape = JsonFormat.Shape.STRING)
                    @Schema(type = "string", pattern = "^[0-9]+$")
                    BigDecimal amount,
            @Schema(types = {"string", "null"}) String category,
            @Schema(types = {"string", "null"}) String note,
            @Schema(
                            types = {"string", "null"},
                            format = "uuid")
                    UUID shiftId,
            @Schema(
                            types = {"string", "null"},
                            format = "uuid")
                    UUID createdBy,
            Instant createdAt,
            boolean hasAttachment,
            boolean editable) {}

    @Schema(name = "CashbookBalances")
    public record Balances(
            @JsonFormat(shape = JsonFormat.Shape.STRING)
                    @Schema(type = "string", pattern = "^-?[0-9]+$")
                    BigDecimal cash,
            @JsonFormat(shape = JsonFormat.Shape.STRING)
                    @Schema(type = "string", pattern = "^-?[0-9]+$")
                    BigDecimal bank) {}

    @Schema(name = "CashbookPage")
    public record Page(
            List<Entry> items,
            long total,
            int page,
            int size,
            Balances balances,
            Balances opening,
            Balances closing) {}

    public record Scope(UUID tenant, UUID branch, UUID actor) {}

    public record Filter(
            String fund, String category, Instant from, Instant until, int page, int size) {}
}
