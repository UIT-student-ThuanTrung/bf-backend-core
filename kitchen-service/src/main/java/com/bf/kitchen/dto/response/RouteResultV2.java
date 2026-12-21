package com.bf.kitchen.dto.response;

import java.util.UUID;

public record RouteResultV2(UUID itemKey, UUID productId, UUID categoryId, UUID prepAreaId, String matchedBy, String serviceMode) {}
