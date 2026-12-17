package com.bf.inventory.production;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bf.inventory.dto.request.SaleConsumptionReversalRequest;
import com.bf.inventory.repository.InventoryRepository;
import com.bf.inventory.repository.PurchaseRepository;
import com.bf.inventory.repository.StockQueryRepository;
import com.bf.inventory.service.SaleConsumptionReversalService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure."
                + "DataSourceAutoConfiguration",
        "spring.flyway.enabled=false",
        "inventory.internal-secret=test-production-gateway",
        "inventory.recipe-secret=test-production-read",
        "ORDER_INVENTORY_SECRET=test-order-writer"
})
class ProductionSecurityTest {

    @Autowired
    WebApplicationContext context;

    @MockitoBean
    InventoryRepository repository;

    @MockitoBean
    StockQueryRepository stocks;

    @MockitoBean
    PurchaseRepository purchases;

    @MockitoBean
    ProductionService service;

    @MockitoBean
    SaleConsumptionReversalService reversals;

    @MockitoBean
    ProductionRecipeClient recipes;

    MockMvc mvc;
    ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    UUID tenant = UUID.randomUUID();
    UUID branch = UUID.randomUUID();
    UUID user = UUID.randomUUID();

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void gatewayAndRecipeCredentialsCannotImpersonateOrder() throws Exception {
        for (String secret : List.of("test-production-gateway", "test-production-read", "wrong-test-secret")) {
            mvc.perform(post("/internal/inventory/consumptions")
                            .header("X-Internal-Secret", secret)
                            .header("X-Tenant-Id", tenant)
                            .header("X-Branch-Id", branch)
                            .header("X-User-Id", user)
                            .header("X-User-Role", "ORDER")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(service, recipes);
    }

    @Test
    void orderCredentialIsRestrictedToConsumptionAndCannotPostProduction() throws Exception {
        mvc.perform(post("/api/v1/inventory/production-batches")
                        .header("X-Internal-Secret", "test-order-writer")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Branch-Id", branch)
                        .header("X-User-Id", user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service, recipes);
    }

    @Test
    void onlyOrderCanPostCancellationWaste() throws Exception {
        String path = "/internal/inventory/consumptions/waste";
        var input = new ProductionModels.CancellationWaste(UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "INPUT_ERROR", true, List.of());
        var body = json.writeValueAsString(input);
        mvc.perform(consumptionRequest(path, "test-production-gateway", body)).andExpect(status().isUnauthorized());
        mvc.perform(consumptionRequest(path, "test-production-read", body)).andExpect(status().isUnauthorized());
        verifyNoInteractions(service, recipes);
        when(service.cancellationWaste(any(), any())).thenReturn(new ProductionModels.Document(
                UUID.randomUUID(), tenant, branch, "WASTE", Instant.now(), "{}", BigDecimal.ZERO, List.of()));
        mvc.perform(consumptionRequest(path, "test-order-writer", body)).andExpect(status().isOk());
        verify(service).cancellationWaste(argThat(w -> w.role().equals("ORDER") && w.tenantId().equals(tenant)
                && w.branchId().equals(branch)), eq(input));
    }

    @Test
    void sequencedEndpointRequiresOrderAndNeverFallsBackToLegacy() throws Exception {
        String legacy = "/internal/inventory/consumptions";
        String sequenced = legacy + "/sequenced";
        var source = new ProductionModels.Consumption(UUID.randomUUID(), UUID.randomUUID(), BigDecimal.ONE,
                Instant.now(), List.of(), ProductionModels.Trigger.DONE, UUID.randomUUID(), 1L, UUID.randomUUID());
        String body = json.writeValueAsString(source);
        var oldSource = new ProductionModels.Consumption(source.sourcePartId(), source.variantId(),
                source.quantity(), source.occurredAt(), source.optionItemIds(), source.trigger());

        mvc.perform(consumptionRequest(sequenced, "test-production-gateway", body))
                .andExpect(status().isUnauthorized());
        mvc.perform(consumptionRequest(sequenced, "test-production-read", body))
                .andExpect(status().isUnauthorized());
        mvc.perform(consumptionRequest(legacy, "test-order-writer", body))
                .andExpect(status().isBadRequest());
        mvc.perform(consumptionRequest(sequenced, "test-order-writer", json.writeValueAsString(oldSource)))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service, recipes);

        var snapshot = new ProductionModels.ConsumptionSnapshot("{}", List.of());
        when(recipes.consumption(any(), any())).thenReturn(snapshot);
        when(service.consume(any(), any(), any())).thenReturn(new ProductionModels.Document(
                UUID.randomUUID(), tenant, branch, "SALE", source.occurredAt(), "{}", BigDecimal.ZERO, List.of()));
        mvc.perform(consumptionRequest(sequenced, "test-order-writer", body)).andExpect(status().isOk());
        verify(service).consume(argThat(w -> w.role().equals("ORDER") && w.tenantId().equals(tenant)
                && w.branchId().equals(branch)), eq(source), eq(snapshot));
    }

    private MockHttpServletRequestBuilder consumptionRequest(
            String path, String credential, String body) {
        return post(path)
                .header("X-Internal-Secret", credential)
                .header("X-Tenant-Id", tenant)
                .header("X-Branch-Id", branch)
                .header("X-User-Id", user)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    @Test
    void trustedOrderAcceptsOnlyDoneOrSentWithoutKds() throws Exception {
        var input = new ProductionModels.Consumption(
                UUID.randomUUID(), UUID.randomUUID(), BigDecimal.ONE, Instant.now(), List.of(),
                ProductionModels.Trigger.DONE);
        var sentInput = new ProductionModels.Consumption(
                UUID.randomUUID(), UUID.randomUUID(), BigDecimal.ONE, Instant.now(), List.of(),
                ProductionModels.Trigger.SENT_WITHOUT_KDS);
        var snapshot = new ProductionModels.ConsumptionSnapshot("{\"version\":1}", List.of());
        when(recipes.consumption(any(), any())).thenReturn(snapshot);
        when(service.consume(any(), any(), any())).thenReturn(
                new ProductionModels.Document(
                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "SALE", Instant.now(),
                        "{}", BigDecimal.ZERO, List.of()));
        String body = json.writeValueAsString(input);
        mvc.perform(post("/internal/inventory/consumptions")
                        .header("X-Internal-Secret", "test-order-writer")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Branch-Id", branch)
                        .header("X-User-Id", user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
        verify(service).consume(
                argThat(w -> w.role().equals("ORDER")
                        && w.tenantId().equals(tenant)
                        && w.branchId().equals(branch)),
                eq(input),
                eq(snapshot));

        String sentBody = json.writeValueAsString(sentInput);
        mvc.perform(post("/internal/inventory/consumptions")
                        .header("X-Internal-Secret", "test-order-writer")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Branch-Id", branch)
                        .header("X-User-Id", user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sentBody))
                .andExpect(status().isOk());
        verify(service).consume(
                argThat(w -> w.role().equals("ORDER")
                        && w.tenantId().equals(tenant)
                        && w.branchId().equals(branch)),
                eq(sentInput),
                eq(snapshot));

        for (String invalid : List.of("\"PAID\"", "\"UNKNOWN_TRIGGER\"", "\"0\"", "0", "1", "null")) {
            mvc.perform(post("/internal/inventory/consumptions")
                            .header("X-Internal-Secret", "test-order-writer")
                            .header("X-Tenant-Id", tenant)
                            .header("X-Branch-Id", branch)
                            .header("X-User-Id", user)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body.replace("\"DONE\"", invalid)))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void trustedOrderCanReverseSaleConsumptionAndUntrustedSecretsAreRejected() throws Exception {
        var req = new SaleConsumptionReversalRequest(
                UUID.randomUUID(), UUID.randomUUID(), "Customer refund");
        String body = json.writeValueAsString(req);
        for (String secret : List.of("test-production-gateway", "test-production-read", "wrong-test-secret")) {
            mvc.perform(post("/internal/inventory/consumptions/reverse")
                            .header("X-Internal-Secret", secret)
                            .header("X-Tenant-Id", tenant)
                            .header("X-Branch-Id", branch)
                            .header("X-User-Id", user)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isUnauthorized());
        }
        when(reversals.reverseSale(any(), any())).thenReturn(
                new ProductionModels.Document(
                        UUID.randomUUID(), tenant, branch, "REVERSAL", Instant.now(),
                        "{}", BigDecimal.ZERO, List.of()));
        mvc.perform(post("/internal/inventory/consumptions/reverse")
                        .header("X-Internal-Secret", "test-order-writer")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Branch-Id", branch)
                        .header("X-User-Id", user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
        verify(reversals).reverseSale(
                argThat(w -> w.role().equals("ORDER")
                        && w.tenantId().equals(tenant)
                        && w.branchId().equals(branch)),
                eq(req));
    }

    @Test
    void quantityPolicyHttpDeniesUnauthorizedRolesAndForgedApproverFields() throws Exception {
        String root = "/api/v1/inventory/consumption-policies";
        String body = "{\"ingredientId\":\"" + UUID.randomUUID()
                + "\",\"stockUnit\":\"g\",\"quantum\":{\"numerator\":\"1\",\"denominator\":\"1000\"},"
                + "\"roundingMode\":\"HALF_UP\",\"usageRule\":\"DIVISIBLE\","
                + "\"effectiveFrom\":\"2035-01-01T00:00:00Z\",\"reason\":\"Explicit fixture\"}";
        mvc.perform(post(root).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        for (String role : List.of("CASHIER", "WAITER", "KITCHEN", "STOREKEEPER")) {
            mvc.perform(post(root)
                            .header("X-Internal-Secret", "test-production-gateway")
                            .header("X-Tenant-Id", tenant)
                            .header("X-Branch-Id", branch)
                            .header("X-User-Id", user)
                            .header("X-User-Role", role)
                            .header("Idempotency-Key", "denied")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isForbidden());
        }
        String approval = "{\"contentHash\":\"" + "0".repeat(64) + "\",\"reason\":\"No delegation\"}";
        mvc.perform(post(root + "/" + UUID.randomUUID() + "/approvals")
                        .header("X-Internal-Secret", "test-production-gateway")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Branch-Id", branch)
                        .header("X-User-Id", user)
                        .header("X-User-Role", "MANAGER")
                        .header("If-Match", "\"1\"")
                        .header("Idempotency-Key", "denied")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(approval))
                .andExpect(status().isForbidden());
        String forged = approval.substring(0, approval.length() - 1) + ",\"approvedBy\":\"" + user + "\"}";
        mvc.perform(post(root + "/" + UUID.randomUUID() + "/approvals")
                        .header("X-Internal-Secret", "test-production-gateway")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Branch-Id", branch)
                        .header("X-User-Id", user)
                        .header("X-User-Role", "OWNER")
                        .header("If-Match", "\"1\"")
                        .header("Idempotency-Key", "forged")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(forged))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(repository);
    }

    @Test
    void storekeeperCannotStartProductionOrCallRecipeTransport() throws Exception {
        String draftBody = json.writeValueAsString(
                new ProductionModels.DraftInput(UUID.randomUUID(), UUID.randomUUID(), BigDecimal.ONE));
        mvc.perform(post("/api/v1/inventory/production-batches")
                        .header("X-Internal-Secret", "test-production-gateway")
                        .header("X-Tenant-Id", tenant)
                        .header("X-Branch-Id", branch)
                        .header("X-User-Id", user)
                        .header("X-User-Role", "STOREKEEPER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(draftBody))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service, recipes);
    }
}
