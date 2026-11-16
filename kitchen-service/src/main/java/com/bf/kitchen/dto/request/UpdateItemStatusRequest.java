package com.bf.kitchen.dto.request;

import com.bf.kitchen.entity.enums.KitchenItemStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateItemStatusRequest {

    @Schema(description = "Target status to transition to. If omitted, performs 1-touch auto-progression: QUEUED -> IN_PROGRESS -> DONE")
    private KitchenItemStatus targetStatus;

    @Builder.Default
    @Schema(description = "Direct 1-touch progression flag. If true, advances to next logical status.")
    private boolean oneTouch = true;
}
