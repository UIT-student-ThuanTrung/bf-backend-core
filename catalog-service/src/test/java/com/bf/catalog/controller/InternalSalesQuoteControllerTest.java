package com.bf.catalog.controller;

import com.bf.catalog.entity.OptionGroup;
import com.bf.catalog.entity.OptionItem;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductBranchSetting;
import com.bf.catalog.entity.ProductOptionGroup;
import com.bf.catalog.entity.ProductVariant;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.entity.enums.UnavailableReason;
import com.bf.catalog.exception.GlobalExceptionHandler;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductBranchSettingRepository;
import com.bf.catalog.repository.ProductOptionGroupRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.catalog.service.SalesQuoteSelectionService;
import com.bf.catalog.service.SalesQuotePreparationService;
import com.bf.catalog.config.OrderRoutingSecurityConfig.ServicePrincipal;
import com.bf.common.exception.BadRequestException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InternalSalesQuoteControllerTest {
    @Test
    void quoteNeverFabricatesPreparationArea() {
        var service = mock(SalesQuoteSelectionService.class);
        var branch = mock(ProductBranchSettingRepository.class);
        UUID tenant = UUID.randomUUID(), variant = UUID.randomUUID();
        when(service.select(tenant, variant, List.of())).thenReturn(new SalesQuoteSelectionService.Selection(
                variant, UUID.randomUUID(), UUID.randomUUID(), BigDecimal.TEN, new BigDecimal("8"), null, Instant.EPOCH, List.of()));
        var controller = new InternalSalesQuoteController(service, branch, new SalesQuotePreparationService(service, branch));
        ReflectionTestUtils.setField(controller, "orderSecret", "QA-route-reproduction");
        assertThatThrownBy(() -> controller.getSalesQuote("QA-route-reproduction", tenant, UUID.randomUUID(),
                new InternalSalesQuoteController.SalesQuoteRequest(variant, 1, List.of(), null)))
                .isInstanceOf(RuntimeException.class);
    }

    private final String secret = "test-secret";
    private final UUID tenantId = UUID.randomUUID(), branchId = UUID.randomUUID(), variantId = UUID.randomUUID();
    private final UUID optionId = UUID.randomUUID(), productId = UUID.randomUUID(), prepArea = UUID.randomUUID();
    private final SalesQuoteSelectionService selections = mock(SalesQuoteSelectionService.class);
    private final ProductBranchSettingRepository branches = mock(ProductBranchSettingRepository.class);

    private InternalSalesQuoteController controller(SalesQuoteSelectionService service) {
        var controller = new InternalSalesQuoteController(service, branches, new SalesQuotePreparationService(service, branches));
        ReflectionTestUtils.setField(controller, "orderSecret", secret);
        return controller;
    }

    private MockMvc mvc(SalesQuoteSelectionService service) {
        return MockMvcBuilders.standaloneSetup(controller(service)).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private SalesQuoteSelectionService.Selection selection() {
        return new SalesQuoteSelectionService.Selection(variantId, productId, UUID.randomUUID(), new BigDecimal("45000"),
                new BigDecimal("8.00"), prepArea, Instant.EPOCH,
                List.of(new SalesQuoteSelectionService.Option(optionId, new BigDecimal("5000"))));
    }

    private String body() {
        return "{\"variantId\":\"" + variantId + "\",\"quantity\":2,\"optionItemIds\":[\"" + optionId + "\"],\"note\":\"it da\"}";
    }

    @Test
    void quoteReturnsExpectedPricingAndVat() throws Exception {
        when(selections.select(tenantId, variantId, List.of(optionId))).thenReturn(selection());
        when(branches.findByTenantIdAndBranchIdAndProductId(tenantId, branchId, productId)).thenReturn(Optional.empty());
        mvc(selections).perform(post("/internal/catalog/sales-quote").header("X-Internal-Secret", secret)
                        .header("X-Tenant-Id", tenantId).header("X-Branch-Id", branchId).contentType("application/json").content(body()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.variantId").value(variantId.toString()))
                .andExpect(jsonPath("$.data.unitPriceSnapshot").value(45000))
                .andExpect(jsonPath("$.data.vatRate").value(8))
                .andExpect(jsonPath("$.data.options[0].optionItemId").value(optionId.toString()))
                .andExpect(jsonPath("$.data.options[0].priceDeltaSnapshot").value(5000))
                .andExpect(jsonPath("$.data.prepAreaId").value(prepArea.toString()))
                .andExpect(jsonPath("$.data.revision").value("v0"));
    }

    @Test
    void quoteRejectsProductMarkedOutOfStockForBranch() {
        when(selections.select(tenantId, variantId, List.of())).thenReturn(selection());
        var setting = ProductBranchSetting.builder().tenantId(tenantId).branchId(branchId)
                .product(Product.builder().id(productId).build()).isAvailable(false)
                .unavailableReason(UnavailableReason.OUT_OF_STOCK).build();
        when(branches.findByTenantIdAndBranchIdAndProductId(tenantId, branchId, productId)).thenReturn(Optional.of(setting));
        assertThatThrownBy(() -> controller(selections).getSalesQuote(secret, tenantId, branchId,
                new InternalSalesQuoteController.SalesQuoteRequest(variantId, 1, List.of(), null)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("out of stock");
    }

    private InternalSalesQuoteController realSelectionController(List<UUID> selected, boolean linked) {
        var variantRepo = mock(ProductVariantRepository.class);
        var itemRepo = mock(OptionItemRepository.class);
        var groupRepo = mock(ProductOptionGroupRepository.class);
        var product = Product.builder().id(productId).tenantId(tenantId).status(ProductStatus.ACTIVE).build();
        var variant = ProductVariant.builder().id(variantId).tenantId(tenantId).product(product).basePrice(BigDecimal.TEN).build();
        var group = OptionGroup.builder().id(UUID.randomUUID()).tenantId(tenantId).selectionType("SINGLE").build();
        var link = ProductOptionGroup.builder().tenantId(tenantId).product(product).optionGroup(group).build();
        when(variantRepo.findByIdAndTenantId(variantId, tenantId)).thenReturn(Optional.of(variant));
        when(groupRepo.findByTenantIdAndProductId(tenantId, productId)).thenReturn(linked ? List.of(link) : List.of());
        when(itemRepo.findByIdInAndTenantId(selected, tenantId)).thenReturn(selected.stream()
                .<OptionItem>map(id -> OptionItem.builder().id(id).tenantId(tenantId).optionGroup(group).build()).toList());
        return controller(new SalesQuoteSelectionService(variantRepo, groupRepo, itemRepo));
    }

    @Test
    void quoteRejectsSameTenantUnlinkedOption() {
        var selected = List.of(optionId);
        assertThatThrownBy(() -> realSelectionController(selected, false).getSalesQuote(secret, tenantId, branchId,
                new InternalSalesQuoteController.SalesQuoteRequest(variantId, 1, selected, null)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void quoteRejectsTwoItemsFromSingleGroup() {
        var selected = List.of(optionId, UUID.randomUUID());
        assertThatThrownBy(() -> realSelectionController(selected, true).getSalesQuote(secret, tenantId, branchId,
                new InternalSalesQuoteController.SalesQuoteRequest(variantId, 1, selected, null)))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void authenticationAndMissingTenantRejectBeforeApplication() throws Exception {
        var mvc = mvc(selections);
        for (String supplied : List.of("", "wrong-secret")) {
            mvc.perform(post("/internal/catalog/sales-quote").header("X-Internal-Secret", supplied)
                    .header("X-Tenant-Id", tenantId).contentType("application/json").content(body()))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.success").value(false));
        }
        mvc.perform(post("/internal/catalog/sales-quote").header("X-Internal-Secret", secret)
                .contentType("application/json").content(body())).andExpect(status().isUnauthorized());
        verifyNoInteractions(selections, branches);
    }

    @Test
    void invalidWireShapeDoesNotReachApplication() throws Exception {
        var mvc = mvc(selections);
        for (String payload : List.of(body().replace("\"quantity\":2", "\"quantity\":0"),
                body().replace("[\"" + optionId + "\"]", "null"), "{}")) {
            mvc.perform(post("/internal/catalog/sales-quote").header("X-Internal-Secret", secret)
                    .header("X-Tenant-Id", tenantId).contentType("application/json").content(payload))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(selections, branches);
    }

    @Test
    void applicationSelectionFailureKeepsBadRequestEnvelope() throws Exception {
        when(selections.select(any(), any(), any())).thenThrow(new BadRequestException("Invalid selection"));
        mvc(selections).perform(post("/internal/catalog/sales-quote").header("X-Internal-Secret", secret)
                .header("X-Tenant-Id", tenantId).contentType("application/json").content(body()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false));
        verifyNoInteractions(branches);
    }

    @Test
    void invalidServerMetadataUsesSafeGenericFailureEnvelope() throws Exception {
        when(selections.select(any(), any(), any())).thenThrow(new SalesQuoteSelectionService.InvalidMetadataException());
        mvc(selections).perform(post("/internal/catalog/sales-quote").header("X-Internal-Secret", secret)
                .header("X-Tenant-Id", tenantId).contentType("application/json").content(body()))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("An unexpected error occurred. Please try again later."));
        verifyNoInteractions(branches);
    }

    @Test
    void v2MissingCategoryKeeps503BeforeUnavailableBranch() throws Exception {
        var selected = selection();
        when(selections.select(tenantId, variantId, List.of(optionId))).thenReturn(
                new SalesQuoteSelectionService.Selection(variantId, productId, null, selected.basePrice(),
                        selected.vatRate(), prepArea, Instant.EPOCH, selected.options()));
        var unavailable = ProductBranchSetting.builder().tenantId(tenantId).branchId(branchId)
                .product(Product.builder().id(productId).build()).isAvailable(false).build();
        when(branches.findByTenantIdAndBranchIdAndProductId(tenantId, branchId, productId))
                .thenReturn(Optional.of(unavailable));
        authenticateQuotePrincipal();
        try {
            mvc(selections).perform(post("/internal/catalog/v2/sales-quote").contentType("application/json")
                    .content(v2Body(tenantId, branchId)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.success").value(false))
                    .andExpect(jsonPath("$.message").value("Quote request rejected"))
                    .andExpect(jsonPath("$.errors.errorCode").value("CATALOG_IDENTITY_UNAVAILABLE"));
            verifyNoInteractions(branches);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void v2BodyScopeAndSchemaRejectBeforeSelection() throws Exception {
        authenticateQuotePrincipal();
        try {
            for (String payload : List.of(v2Body(UUID.randomUUID(), branchId),
                    v2Body(tenantId, UUID.randomUUID()), v2Body(tenantId, branchId).replace("schemaVersion\":2", "schemaVersion\":3"))) {
                mvc(selections).perform(post("/internal/catalog/v2/sales-quote").contentType("application/json")
                        .content(payload)).andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.errors.errorCode").value("SERVICE_SCOPE_FORBIDDEN"));
            }
            verifyNoInteractions(selections, branches);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void authenticateQuotePrincipal() {
        var principal = new ServicePrincipal("order-service", tenantId, branchId, "ar11-unit-fixture",
                Set.of("CATALOG_SALES_QUOTE"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    private String v2Body(UUID tenant, UUID branch) {
        return "{\"schemaVersion\":2,\"requestId\":\"" + UUID.randomUUID() + "\",\"tenantId\":\"" + tenant
                + "\",\"branchId\":\"" + branch + "\",\"variantId\":\"" + variantId
                + "\",\"quantity\":2,\"optionItemIds\":[\"" + optionId + "\"]}";
    }
}
