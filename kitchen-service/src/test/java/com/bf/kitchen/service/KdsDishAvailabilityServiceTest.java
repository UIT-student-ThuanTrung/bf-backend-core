package com.bf.kitchen.service;

import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.InternalAuthFilter;
import com.bf.kitchen.security.KitchenScopeGuard;
import com.bf.kitchen.repository.StaffPrepAreaAssignmentRepository;
import org.springframework.security.core.context.SecurityContextHolder;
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
import com.bf.kitchen.entity.enums.PrepTargetType;
import com.bf.kitchen.repository.PrepAreaProductMappingRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.service.impl.KdsDishAvailabilityServiceImpl;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KdsDishAvailabilityServiceTest {

    @Mock
    private CatalogIntegrationClient catalogClient;

    @Mock
    private OrderIntegrationClient orderClient;

    @Mock
    private KitchenEventPublisher eventPublisher;

    @Mock
    private PrepAreaRepository prepAreaRepository;

    @Mock
    private PrepAreaProductMappingRepository mappingRepository;

    @InjectMocks
    private KdsDishAvailabilityServiceImpl dishAvailabilityService;

    private UUID tenantId;
    private UUID branchId;
    private UUID productId;
    private UUID actorId;
    private UUID prepAreaId;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        branchId = UUID.randomUUID();
        productId = UUID.randomUUID();
        actorId = UUID.randomUUID();
        prepAreaId = UUID.randomUUID();

        TenantContextHolder.setTenantId(tenantId);
        TenantContextHolder.setBranchId(branchId);
        InternalAuthFilter.setAuthenticationContext(actorId.toString(), "OWNER");
        PrepArea authorizedArea = PrepArea.builder().id(prepAreaId).tenantId(tenantId).branchId(branchId)
                .areaCode("AUTHORIZED").areaName("Authorized test station").build();
        lenient().when(prepAreaRepository.findByBranchIdAndIsActiveTrue(branchId)).thenReturn(List.of(authorizedArea));
        lenient().when(mappingRepository.findScopedMappings(tenantId, branchId)).thenReturn(List.of(
                PrepAreaProductMapping.builder().tenantId(tenantId).branchId(branchId).prepArea(authorizedArea)
                        .targetType(PrepTargetType.PRODUCT).targetId(productId).build()));
        KitchenScopeGuard guard = new KitchenScopeGuard(mock(StaffPrepAreaAssignmentRepository.class),
                prepAreaRepository, mappingRepository);
        dishAvailabilityService = new KdsDishAvailabilityServiceImpl(guard, catalogClient, orderClient, eventPublisher,
                prepAreaRepository, mappingRepository);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("US-12: Mark dish out of stock from KDS publishes event and warns draft orders")
    void markDishOutOfStock_success() {
        MarkDishOutOfStockRequest request = new MarkDishOutOfStockRequest(
                "OUT_OF_STOCK",
                "Hết trứng gà tươi",
                true,
                null
        );

        BranchAvailabilityClientDto catalogDto = new BranchAvailabilityClientDto(
                UUID.randomUUID(),
                tenantId,
                branchId,
                productId,
                "SP-CPTRUNG",
                "Cà phê Trứng",
                false,
                "OUT_OF_STOCK",
                "Hết trứng gà tươi",
                Instant.now().plus(1, ChronoUnit.DAYS),
                actorId,
                Instant.now()
        );

        when(catalogClient.updateBranchAvailability(eq(productId), eq(branchId), any(UpdateBranchAvailabilityClientRequest.class)))
                .thenReturn(Optional.of(catalogDto));

        DraftOrdersCheckClientResponse.DraftOrderSummaryClientDto draftOrder =
                new DraftOrdersCheckClientResponse.DraftOrderSummaryClientDto(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "Bàn 05",
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        2,
                        UUID.randomUUID()
                );

        DraftOrdersCheckClientResponse draftResponse = new DraftOrdersCheckClientResponse(
                productId,
                branchId,
                1,
                2,
                List.of(draftOrder)
        );

        when(orderClient.checkDraftOrders(productId, branchId))
                .thenReturn(Optional.of(draftResponse));

        DishAvailabilityResponse response = dishAvailabilityService.markDishOutOfStock(
                branchId, productId, request, actorId, "Barista Nam");

        assertThat(response).isNotNull();
        assertThat(response.getProductId()).isEqualTo(productId);
        assertThat(response.getProductName()).isEqualTo("Cà phê Trứng");
        assertThat(response.isAvailable()).isFalse();
        assertThat(response.getUnavailableReason()).isEqualTo("OUT_OF_STOCK");
        assertThat(response.getReasonDetail()).isEqualTo("Hết trứng gà tươi");
        assertThat(response.getAffectedDraftOrdersCount()).isEqualTo(1);
        assertThat(response.getAffectedDraftOrders()).hasSize(1);
        assertThat(response.getAffectedDraftOrders().get(0).getTableLabel()).isEqualTo("Bàn 05");

        ArgumentCaptor<KitchenRealtimeEvent> eventCaptor = ArgumentCaptor.forClass(KitchenRealtimeEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());

        KitchenRealtimeEvent published = eventCaptor.getValue();
        assertThat(published.getEventType()).isEqualTo("DISH_AVAILABILITY_CHANGED");
        assertThat(published.getIsAvailable()).isFalse();
        assertThat(published.getProductName()).isEqualTo("Cà phê Trứng");
        assertThat(published.isHasSoundAlert()).isTrue();
        assertThat(published.getAffectedDraftOrdersCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("US-12: Resume dish from KDS re-enables serving and broadcasts event")
    void resumeDish_success() {
        BranchAvailabilityClientDto catalogDto = new BranchAvailabilityClientDto(
                UUID.randomUUID(),
                tenantId,
                branchId,
                productId,
                "SP-CPTRUNG",
                "Cà phê Trứng",
                true,
                null,
                null,
                null,
                actorId,
                Instant.now()
        );

        when(catalogClient.updateBranchAvailability(eq(productId), eq(branchId), any(UpdateBranchAvailabilityClientRequest.class)))
                .thenReturn(Optional.of(catalogDto));

        DishAvailabilityResponse response = dishAvailabilityService.resumeDish(
                branchId, productId, actorId, "Barista Nam");

        assertThat(response).isNotNull();
        assertThat(response.isAvailable()).isTrue();
        assertThat(response.getUnavailableReason()).isNull();

        ArgumentCaptor<KitchenRealtimeEvent> eventCaptor = ArgumentCaptor.forClass(KitchenRealtimeEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());

        KitchenRealtimeEvent published = eventCaptor.getValue();
        assertThat(published.getEventType()).isEqualTo("DISH_AVAILABILITY_CHANGED");
        assertThat(published.getIsAvailable()).isTrue();
        assertThat(published.getProductName()).isEqualTo("Cà phê Trứng");
    }

    @Test
    @DisplayName("US-12: Get dishes status by prep area returns mapped dishes availability")
    void getDishesStatusByPrepArea_success() {
        PrepArea prepArea = PrepArea.builder()
                .id(prepAreaId)
                .tenantId(tenantId)
                .branchId(branchId)
                .areaCode("BAR")
                .areaName("Quầy Bar")
                .build();

        when(prepAreaRepository.findByIdAndBranchId(prepAreaId, branchId))
                .thenReturn(Optional.of(prepArea));

        PrepAreaProductMapping mapping = PrepAreaProductMapping.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantId)
                .branchId(branchId)
                .prepArea(prepArea)
                .targetType(PrepTargetType.PRODUCT)
                .targetId(productId)
                .build();

        when(mappingRepository.findByBranchIdAndPrepAreaId(branchId, prepAreaId))
                .thenReturn(List.of(mapping));

        BranchAvailabilityClientDto catalogDto = new BranchAvailabilityClientDto(
                UUID.randomUUID(),
                tenantId,
                branchId,
                productId,
                "SP-CPTRUNG",
                "Cà phê Trứng",
                false,
                "OUT_OF_STOCK",
                "Hết trứng",
                null,
                actorId,
                Instant.now()
        );

        when(catalogClient.getBatchBranchAvailability(branchId, List.of(productId), Collections.emptyList()))
                .thenReturn(List.of(catalogDto));

        List<PrepAreaDishStatusResponse> responses = dishAvailabilityService.getDishesStatusByPrepArea(
                branchId, prepAreaId);

        assertThat(responses).hasSize(1);
        assertThat(responses.get(0).getProductId()).isEqualTo(productId);
        assertThat(responses.get(0).getProductName()).isEqualTo("Cà phê Trứng");
        assertThat(responses.get(0).isAvailable()).isFalse();
        assertThat(responses.get(0).getUnavailableReason()).isEqualTo("OUT_OF_STOCK");
    }

    @Test
    @DisplayName("US-12: Get dishes status with Category mapping passes categoryId to batch query")
    void getDishesStatusByPrepArea_withCategoryMapping_success() {
        PrepArea prepArea = PrepArea.builder()
                .id(prepAreaId)
                .tenantId(tenantId)
                .branchId(branchId)
                .areaCode("BAR")
                .areaName("Quầy Bar")
                .build();

        when(prepAreaRepository.findByIdAndBranchId(prepAreaId, branchId))
                .thenReturn(Optional.of(prepArea));

        UUID categoryId = UUID.randomUUID();
        PrepAreaProductMapping catMapping = PrepAreaProductMapping.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantId)
                .branchId(branchId)
                .prepArea(prepArea)
                .targetType(PrepTargetType.CATEGORY)
                .targetId(categoryId)
                .build();

        when(mappingRepository.findByBranchIdAndPrepAreaId(branchId, prepAreaId))
                .thenReturn(List.of(catMapping));

        BranchAvailabilityClientDto catalogDto = new BranchAvailabilityClientDto(
                UUID.randomUUID(),
                tenantId,
                branchId,
                productId,
                "SP-BACXIU",
                "Bạc Xỉu",
                true,
                null,
                null,
                null,
                actorId,
                Instant.now()
        );

        when(catalogClient.getBatchBranchAvailability(branchId, Collections.emptyList(), List.of(categoryId)))
                .thenReturn(List.of(catalogDto));

        List<PrepAreaDishStatusResponse> responses = dishAvailabilityService.getDishesStatusByPrepArea(
                branchId, prepAreaId);

        assertThat(responses).hasSize(1);
        assertThat(responses.get(0).getProductName()).isEqualTo("Bạc Xỉu");
        assertThat(responses.get(0).isAvailable()).isTrue();
    }

    @Test
    @DisplayName("US-12: Get dishes status throws ResourceNotFoundException when prep area does not exist")
    void getDishesStatusByPrepArea_prepAreaNotFound_throwsException() {
        when(prepAreaRepository.findByIdAndBranchId(prepAreaId, branchId))
                .thenReturn(Optional.empty());

        org.junit.jupiter.api.Assertions.assertThrows(
                ResourceNotFoundException.class,
                () -> dishAvailabilityService.getDishesStatusByPrepArea(branchId, prepAreaId)
        );
    }

    @Test
    @DisplayName("US-12: Mark dish out of stock throws ResourceNotFoundException when catalog client fails")
    void markDishOutOfStock_catalogFails_throwsException() {
        MarkDishOutOfStockRequest request = new MarkDishOutOfStockRequest(
                "OUT_OF_STOCK",
                "Hết hàng",
                true,
                null
        );

        when(catalogClient.updateBranchAvailability(eq(productId), eq(branchId), any(UpdateBranchAvailabilityClientRequest.class)))
                .thenReturn(Optional.empty());

        org.junit.jupiter.api.Assertions.assertThrows(
                ResourceNotFoundException.class,
                () -> dishAvailabilityService.markDishOutOfStock(branchId, productId, request, actorId, "Barista Nam")
        );
    }
}
