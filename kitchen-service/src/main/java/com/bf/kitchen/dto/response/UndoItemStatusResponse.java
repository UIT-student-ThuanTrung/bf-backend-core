package com.bf.kitchen.dto.response;

import com.bf.kitchen.entity.enums.KitchenItemStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UndoItemStatusResponse {

    private UUID itemId;
    private KitchenItemStatus previousStatus;
    private KitchenItemStatus currentStatus;
    private String message;
}
