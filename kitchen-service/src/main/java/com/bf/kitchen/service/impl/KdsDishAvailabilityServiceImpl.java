package com.bf.kitchen.service.impl;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.client.CatalogIntegrationClient;
import com.bf.kitchen.client.OrderIntegrationClient;
import com.bf.kitchen.client.dto.BranchAvailabilityClientDto;
import com.bf.kitchen.client.dto.DraftOrdersCheckClientResponse;
import com.bf.kitchen.client.dto.UpdateBranchAvailabilityClientRequest;
import com.bf.kitchen.dto.request.MarkDishOutOfStockRequest;
import com.bf.kitchen.dto.response.DishAvailabilityResponse;
import com.bf.kitchen.dto.response.PrepAreaDishStatusResponse;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.entity.PrepAreaProductMapping;
import com.bf.kitchen.entity.enums.TargetType;
import com.bf.kitchen.repository.PrepAreaProductMappingRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.service.KdsDishAvailabilityService;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class KdsDishAvailabilityServiceImpl implements KdsDishAvailabilityService {

    private final CatalogIntegrationClient catalogClient;
    private final OrderIntegrationClient orderClient;
    private final KitchenEventPublisher eventPublisher;
    private final PrepAreaRepository prepAreaRepository;
    private final PrepAreaProductMappingRepository mappingRepository;

    @Override
    public DishAvailabilityResponse markDishOutOfStock(
            UUID branchId, UUID productId, MarkDishOutOfStockRequest request, UUID actorId, String actorName) {

        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("[KDS OUT OF STOCK] Actor '{}' ({}) reporting product '{}' out of stock in branch '{}'",
                actorName, actorId, productId, branchId);

        // 1. Update product availability in catalog-service via internal client
        UpdateBranchAvailabilityClientRequest clientRequest = new UpdateBranchAvailabilityClientRequest(
                branchId,
                false,
                request.reason() != null ? request.reason() : "OUT_OF_STOCK",
                request.reasonDetail(),
                request.customResumeTime(),
                request.autoResumeOnNewDay()
        );

        Optional<BranchAvailabilityClientDto> catalogResult = catalogClient.updateBranchAvailability(
                productId, branchId, clientRequest);

        String productName = catalogResult.map(BranchAvailabilityClientDto::productName).orElse("Món ăn (" + productId + ")");
        String productCode = catalogResult.map(BranchAvailabilityClientDto::productCode).orElse(null);
        Instant resumeAt = catalogResult.map(BranchAvailabilityClientDto::availableAgainAt).orElse(request.customResumeTime());

        // 2. Query draft orders currently containing this product in order-service
        Optional<DraftOrdersCheckClientResponse> draftCheck = orderClient.checkDraftOrders(productId, branchId);
        int affectedCount = draftCheck.map(DraftOrdersCheckClientResponse::totalDraftOrders).orElse(0);
        List<DishAvailabilityResponse.DraftOrderSummaryDto> affectedList = draftCheck
                .map(d -> d.draftOrders().stream()
                        .map(o -> new DishAvailabilityResponse.DraftOrderSummaryDto(
                                o.orderId(), o.tableId(), o.tableLabel(), o.quantity(), o.createdBy()))
                        .toList())
                .orElse(Collections.emptyList());

        // 3. Broadcast real-time STOMP event to Web POS and all KDS in the branch
        KitchenRealtimeEvent event = KitchenRealtimeEvent.builder()
                .eventType("DISH_AVAILABILITY_CHANGED")
                .tenantId(tenantId)
                .branchId(branchId)
                .productId(productId)
                .productCode(productCode)
                .productName(productName)
                .isAvailable(false)
                .unavailableReason(request.reason() != null ? request.reason() : "OUT_OF_STOCK")
                .reasonDetail(request.reasonDetail())
                .availableAgainAt(resumeAt)
                .affectedDraftOrdersCount(affectedCount)
                .hasSoundAlert(true)
                .message(String.format("Bếp/Bar báo tạm ngưng phục vụ món '%s' (Lý do: %s).",
                        productName, request.reasonDetail() != null ? request.reasonDetail() : request.reason()))
                .timestamp(Instant.now())
                .build();

        eventPublisher.publishEvent(event);
        log.info("[KDS OUT OF STOCK] Published WebSocket event for product '{}' to branch '{}'", productName, branchId);

        return DishAvailabilityResponse.builder()
                .productId(productId)
                .productCode(productCode)
                .productName(productName)
                .branchId(branchId)
                .isAvailable(false)
                .unavailableReason(request.reason() != null ? request.reason() : "OUT_OF_STOCK")
                .reasonDetail(request.reasonDetail())
                .availableAgainAt(resumeAt)
                .updatedBy(actorId)
                .updatedAt(Instant.now())
                .affectedDraftOrdersCount(affectedCount)
                .affectedDraftOrders(affectedList)
                .build();
    }

    @Override
    public DishAvailabilityResponse resumeDish(
            UUID branchId, UUID productId, UUID actorId, String actorName) {

        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("[KDS RESUME DISH] Actor '{}' ({}) resuming product '{}' in branch '{}'",
                actorName, actorId, productId, branchId);

        UpdateBranchAvailabilityClientRequest clientRequest = new UpdateBranchAvailabilityClientRequest(
                branchId,
                true,
                null,
                null,
                null,
                false
        );

        Optional<BranchAvailabilityClientDto> catalogResult = catalogClient.updateBranchAvailability(
                productId, branchId, clientRequest);

        String productName = catalogResult.map(BranchAvailabilityClientDto::productName).orElse("Món ăn (" + productId + ")");
        String productCode = catalogResult.map(BranchAvailabilityClientDto::productCode).orElse(null);

        // Broadcast real-time STOMP event
        KitchenRealtimeEvent event = KitchenRealtimeEvent.builder()
                .eventType("DISH_AVAILABILITY_CHANGED")
                .tenantId(tenantId)
                .branchId(branchId)
                .productId(productId)
                .productCode(productCode)
                .productName(productName)
                .isAvailable(true)
                .unavailableReason(null)
                .reasonDetail(null)
                .availableAgainAt(null)
                .affectedDraftOrdersCount(0)
                .hasSoundAlert(false)
                .message(String.format("Món '%s' đã được mở lại phục vụ bình thường.", productName))
                .timestamp(Instant.now())
                .build();

        eventPublisher.publishEvent(event);
        log.info("[KDS RESUME DISH] Published WebSocket event for product '{}' resumed in branch '{}'", productName, branchId);

        return DishAvailabilityResponse.builder()
                .productId(productId)
                .productCode(productCode)
                .productName(productName)
                .branchId(branchId)
                .isAvailable(true)
                .unavailableReason(null)
                .reasonDetail(null)
                .availableAgainAt(null)
                .updatedBy(actorId)
                .updatedAt(Instant.now())
                .affectedDraftOrdersCount(0)
                .affectedDraftOrders(Collections.emptyList())
                .build();
    }

    @Override
    public List<PrepAreaDishStatusResponse> getDishesStatusByPrepArea(UUID branchId, UUID prepAreaId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        PrepArea prepArea = prepAreaRepository.findById(prepAreaId).orElse(null);
        String prepAreaName = prepArea != null ? prepArea.getAreaName() : "Khu vực chế biến";

        List<PrepAreaProductMapping> mappings = mappingRepository.findByBranchIdAndPrepAreaId(branchId, prepAreaId);
        List<PrepAreaDishStatusResponse> result = new ArrayList<>();

        for (PrepAreaProductMapping m : mappings) {
            if (m.getTargetType() == TargetType.PRODUCT) {
                UUID productId = m.getTargetId();
                Optional<BranchAvailabilityClientDto> avail = catalogClient.getBranchAvailability(productId, branchId);

                boolean isAvail = avail.map(BranchAvailabilityClientDto::isAvailable).orElse(true);
                String reason = avail.map(BranchAvailabilityClientDto::unavailableReason).orElse(null);
                String detail = avail.map(BranchAvailabilityClientDto::reasonDetail).orElse(null);
                Instant resumeAt = avail.map(BranchAvailabilityClientDto::availableAgainAt).orElse(null);
                String name = avail.map(BranchAvailabilityClientDto::productName).orElse("Món " + productId);
                String code = avail.map(BranchAvailabilityClientDto::productCode).orElse(null);

                result.add(PrepAreaDishStatusResponse.builder()
                        .productId(productId)
                        .productCode(code)
                        .productName(name)
                        .prepAreaId(prepAreaId)
                        .prepAreaName(prepAreaName)
                        .isAvailable(isAvail)
                        .unavailableReason(reason)
                        .reasonDetail(detail)
                        .availableAgainAt(resumeAt)
                        .build());
            }
        }

        return result;
    }

    @Override
    public DishAvailabilityResponse getDishAvailability(UUID branchId, UUID productId) {
        Optional<BranchAvailabilityClientDto> avail = catalogClient.getBranchAvailability(productId, branchId);
        return DishAvailabilityResponse.builder()
                .productId(productId)
                .productCode(avail.map(BranchAvailabilityClientDto::productCode).orElse(null))
                .productName(avail.map(BranchAvailabilityClientDto::productName).orElse("Món " + productId))
                .branchId(branchId)
                .isAvailable(avail.map(BranchAvailabilityClientDto::isAvailable).orElse(true))
                .unavailableReason(avail.map(BranchAvailabilityClientDto::unavailableReason).orElse(null))
                .reasonDetail(avail.map(BranchAvailabilityClientDto::reasonDetail).orElse(null))
                .availableAgainAt(avail.map(BranchAvailabilityClientDto::availableAgainAt).orElse(null))
                .updatedBy(avail.map(BranchAvailabilityClientDto::updatedBy).orElse(null))
                .updatedAt(avail.map(BranchAvailabilityClientDto::updatedAt).orElse(null))
                .affectedDraftOrdersCount(0)
                .affectedDraftOrders(Collections.emptyList())
                .build();
    }
}
