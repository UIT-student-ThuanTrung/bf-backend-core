package com.bf.table.dto.request;

import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record VerifyTableRequest(@NotNull UUID tableId) {}
