package com.bf.catalog.dto.response;

import java.util.UUID;

public record ProductReference(UUID id, String productCode, String productName, String unit) {}
