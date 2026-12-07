package com.bf.kitchen.service;

import com.bf.kitchen.dto.request.CancelKitchenItemDto;
import com.bf.kitchen.dto.request.ModifyKitchenItemDto;
import com.bf.kitchen.dto.request.MoveTableKitchenDto;

import java.util.UUID;

public interface KitchenTicketUpdateService {

    void cancelItem(UUID tenantId, UUID branchId, CancelKitchenItemDto event);

    void modifyItem(UUID tenantId, UUID branchId, ModifyKitchenItemDto event);

    void moveTable(UUID tenantId, UUID branchId, MoveTableKitchenDto event);
}
