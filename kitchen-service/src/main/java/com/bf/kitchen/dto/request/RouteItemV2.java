package com.bf.kitchen.dto.request;

import java.util.UUID;

public record RouteItemV2(UUID itemKey, UUID productId, UUID categoryId) {}
