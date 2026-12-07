package com.bf.table.dto.response;

import java.util.UUID;

public record DurableAck(UUID eventId, boolean durable) {}
