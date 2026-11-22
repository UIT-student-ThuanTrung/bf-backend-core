package com.bf.kitchen.internal.dto;

import java.util.UUID;

public record KitchenDurableAck(
        UUID eventId,
        boolean durable
) {}
