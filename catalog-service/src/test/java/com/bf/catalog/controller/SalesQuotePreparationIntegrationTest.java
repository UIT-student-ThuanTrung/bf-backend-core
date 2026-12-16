package com.bf.catalog.controller;

import com.bf.catalog.dto.request.SalesQuoteRequest;
import com.bf.catalog.dto.request.QuoteV2Request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bf.catalog.entity.Category;
import com.bf.catalog.entity.OptionGroup;
import com.bf.catalog.entity.OptionItem;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductOptionGroup;
import com.bf.catalog.entity.ProductVariant;
import com.bf.catalog.entity.enums.UnavailableReason;
import com.bf.common.multitenancy.TenantContextFilter;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.InternalAuthFilter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/** Full Spring/MockMvc/H2 characterization. Existing provider gates supply separate TCP/PostgreSQL evidence. */
@SpringBootTest(properties = {"spring.jpa.open-in-view=false", "spring.jpa.show-sql=false"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SalesQuotePreparationIntegrationTest {
    private static final UUID TENANT = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BRANCH = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final String LEGACY_SECRET = "ar11-legacy-test-only";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String MENU_TEST_KEY = token();
    private static final String QUOTE_TOKEN = token();
    private static final String OTHER_PURPOSE_TOKEN = token();
    private static final Path DIRECTORY = temporaryDirectory();
    private static final Path GRANTS = DIRECTORY.resolve("grants.json");
    private static final Map<String, Object> CHARACTERIZATION = new LinkedHashMap<>();

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private EntityManager entities;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    private MockMvc mvc;
    private UUID product;
    private UUID variant;
    private UUID option;
    private UUID prepArea;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:ar11_" + DIRECTORY.getFileName()
                + ";DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;MODE=PostgreSQL");
        registry.add("security.internal.secret-key", () -> MENU_TEST_KEY);
        registry.add("catalog.order-secret", () -> LEGACY_SECRET);
        registry.add("bf.service-trust.grants-file", GRANTS::toString);
        registry.add("bf.service-trust.environment", () -> "ar11-test");
        registry.add("spring.jpa.properties.hibernate.session_factory.statement_inspector", QuoteSqlInspector.class::getName);
    }

    @BeforeEach
    void setUpOwnedFixture() throws Exception {
        writeRegistry();
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(TenantContextFilter.class), context.getBean(InternalAuthFilter.class))
                .apply(springSecurity()).build();
        TenantContextHolder.setTenantId(TENANT);
        TenantContextHolder.setBranchId(BRANCH);
        new TransactionTemplate(transactionManager).executeWithoutResult(transaction -> {
            String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 20);
            var category = Category.builder().categoryCode(suffix).categoryName("AR11 menu").build();
            entities.persist(category);
            prepArea = UUID.randomUUID();
            var item = Product.builder().category(category).productCode(suffix).productName("AR11 tea")
                    .price(new BigDecimal("45000.50")).unit("cup").vatRate(new BigDecimal("8.00"))
                    .prepAreaId(prepArea).build();
            entities.persist(item);
            var size = ProductVariant.builder().product(item).sizeCode("M").sizeName("Medium")
                    .basePrice(new BigDecimal("45000.50")).build();
            entities.persist(size);
            var group = OptionGroup.builder().groupCode(suffix).groupName("AR11 options")
                    .selectionType("MULTI").minSelect(0).maxSelect(3).build();
            entities.persist(group);
            var topping = OptionItem.builder().optionGroup(group).itemCode(suffix).itemName("AR11 topping")
                    .priceDelta(new BigDecimal("5000.50")).build();
            entities.persist(topping);
            entities.persist(ProductOptionGroup.builder().product(item).optionGroup(group).build());
            entities.flush();
            product = item.getId();
            variant = size.getId();
            option = topping.getId();
        });
        TenantContextHolder.clear();
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        QuoteSqlInspector.begin();
    }

    @Test
    void menuReadsOnlyLinkedActiveChoicesForTheSignedInBranch() throws Exception {
        for (String role : List.of("CASHIER", "WAITER")) {
            var response = menuMvc().perform(menuRequest(role, TENANT)).andExpect(status().isOk()).andReturn();
            var menu = body(response).path("data");
            assertThat(menu.path("branchId").asText()).isEqualTo(BRANCH.toString());
            assertThat(menu.path("productId").asText()).isEqualTo(product.toString());
            assertThat(menu.path("available").asBoolean()).isTrue();
            var groups = menu.path("groups");
            assertThat(groups.size()).isOne();
            assertThat(groups.get(0).path("maxSelect").asInt()).isEqualTo(3);
            var choices = groups.get(0).path("items");
            assertThat(choices.size()).isOne();
            assertThat(choices.get(0).path("id").asText()).isEqualTo(option.toString());
            assertThat(choices.get(0).path("priceDelta").decimalValue()).isEqualByComparingTo("5001");
        }
    }

    @Test
    void menuRejectsForeignTenantAndKitchenActor() throws Exception {
        menuMvc().perform(menuRequest("CASHIER", UUID.randomUUID())).andExpect(status().isNotFound());
        menuMvc().perform(menuRequest("KITCHEN", TENANT)).andExpect(status().isForbidden());
    }

    @Test
    void menuOmitsOptionsWhenTheBranchHasSuspendedSales() throws Exception {
        unavailable();
        var response = menuMvc().perform(menuRequest("CASHIER", TENANT)).andExpect(status().isOk()).andReturn();
        var menu = body(response).path("data");
        assertThat(menu.path("available").asBoolean(true)).isFalse();
        assertThat(menu.path("groups").size()).isZero();
    }

    // The production Spring Security chain already runs InternalAuthFilter.
    private MockMvc menuMvc() {
        return MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(TenantContextFilter.class))
                .apply(springSecurity()).build();
    }

    private MockHttpServletRequestBuilder menuRequest(String role, UUID tenant) {
        return get("/api/v1/products/{id}/pos-options", product).secure(true)
                .header("X-Internal-Secret", MENU_TEST_KEY)
                .header("X-User-Id", UUID.randomUUID()).header("X-User-Role", role)
                .header("X-Tenant-Id", tenant).header("X-Branch-Id", BRANCH);
    }

    @AfterEach
    void clearsRequestAndObserverState() {
        QuoteSqlInspector.end();
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @AfterAll
    static void closeOwnedResources(@Autowired ConfigurableApplicationContext application) throws Exception {
        new TestContextManager(SalesQuotePreparationIntegrationTest.class).getTestContext()
                .markApplicationContextDirty(DirtiesContext.HierarchyMode.CURRENT_LEVEL);
        assertThat(application.isActive()).isFalse();
        Files.deleteIfExists(GRANTS);
        Files.delete(DIRECTORY);
        CHARACTERIZATION.put("cleanup", Map.of("contextClosed", !application.isActive(),
                "grantDirectoryRemoved", !Files.exists(DIRECTORY)));
        Path report = Path.of("build/cat-ar11/characterization.json");
        Files.createDirectories(report.getParent());
        JSON.writerWithDefaultPrettyPrinter().writeValue(report.toFile(), CHARACTERIZATION);
    }

    @Test
    void v2PreservesFactsAndSelectionTransactionBeforeSingleAvailabilityRead() throws Exception {
        Instant before = Instant.now();
        var result = mvc.perform(v2(TENANT, BRANCH, QUOTE_TOKEN)).andExpect(status().isOk()).andReturn();
        assertFacts(result, before);
        assertSelectionThenAvailability();
        record("v2-valid", result);
    }

    @Test
    void v2UsesBranchPriceAndRejectsAnAdministrativePause() throws Exception {
        jdbc.update("insert into product_branch_settings"
                + "(id,tenant_id,branch_id,product_id,is_available,menu_price,created_at,updated_at)"
                + " values(?,?,?,?,true,57000,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                UUID.randomUUID(), TENANT, BRANCH, product);
        QuoteSqlInspector.begin();
        var result = mvc.perform(v2(TENANT, BRANCH, QUOTE_TOKEN)).andExpect(status().isOk()).andReturn();
        assertThat(body(result).at("/data/unitPriceSnapshot").asInt()).isEqualTo(57000);
        assertSelectionThenAvailability();
        jdbc.update("update product_branch_settings set menu_available=false where product_id=?", product);
        QuoteSqlInspector.begin();
        mvc.perform(v2(TENANT, BRANCH, QUOTE_TOKEN)).andExpect(status().isBadRequest());
        assertSelectionThenAvailability();
    }

    @Test
    void unavailableBranchRejectsAfterOneScopedAvailabilityRead() throws Exception {
        unavailable();
        QuoteSqlInspector.begin();
        var result = mvc.perform(v2(TENANT, BRANCH, QUOTE_TOKEN)).andExpect(status().isBadRequest()).andReturn();
        assertThat(body(result).path("message").asText()).contains("out of stock");
        assertSelectionThenAvailability();
        record("v2-unavailable", result);
    }

    @Test
    void otherBranchSettingDoesNotChangeTheQuotedBranch() throws Exception {
        jdbc.update("insert into product_branch_settings(id,tenant_id,branch_id,product_id,is_available,created_at,updated_at)"
                + " values(?,?,?,?,false,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)", UUID.randomUUID(), TENANT,
                UUID.randomUUID(), product);
        QuoteSqlInspector.begin();
        var result = mvc.perform(v2(TENANT, BRANCH, QUOTE_TOKEN)).andExpect(status().isOk()).andReturn();
        assertSelectionThenAvailability();
        record("v2-other-branch", result);
    }

    @Test
    void inactiveProductRejectsBeforeAvailability() throws Exception {
        jdbc.update("update products set status='INACTIVE' where id=?", product);
        QuoteSqlInspector.begin();
        var result = mvc.perform(v2(TENANT, BRANCH, QUOTE_TOKEN)).andExpect(status().isBadRequest()).andReturn();
        assertThat(availabilityReads()).isZero();
        record("v2-inactive", result);
    }

    @Test
    void unlinkedOptionRejectsBeforeAvailability() throws Exception {
        jdbc.update("delete from product_option_groups where product_id=?", product);
        QuoteSqlInspector.begin();
        var result = mvc.perform(v2(TENANT, BRANCH, QUOTE_TOKEN)).andExpect(status().isBadRequest()).andReturn();
        assertThat(availabilityReads()).isZero();
        record("v2-unlinked", result);
    }

    @Test
    void foreignVariantRejectsBeforeAvailability() throws Exception {
        jdbc.update("update product_variants set tenant_id=? where id=?", UUID.randomUUID(), variant);
        QuoteSqlInspector.begin();
        var result = mvc.perform(v2(TENANT, BRANCH, QUOTE_TOKEN)).andExpect(status().isNotFound()).andReturn();
        assertThat(availabilityReads()).isZero();
        record("v2-foreign-variant", result);
    }

    @Test
    void purposeScopeCorrelationAndMissingCredentialRejectBeforeAnyQuery() throws Exception {
        for (var request : List.of(v2(TENANT, BRANCH, OTHER_PURPOSE_TOKEN),
                v2(UUID.randomUUID(), BRANCH, QUOTE_TOKEN), v2(TENANT, UUID.randomUUID(), QUOTE_TOKEN))) {
            QuoteSqlInspector.begin();
            mvc.perform(request).andExpect(status().isForbidden());
            assertThat(QuoteSqlInspector.observations()).isEmpty();
        }
        QuoteSqlInspector.begin();
        var result = mvc.perform(v2(TENANT, BRANCH, null)).andExpect(status().isUnauthorized()).andReturn();
        assertThat(QuoteSqlInspector.observations()).isEmpty();
        record("v2-denied-before-query", result);
    }

    @Test
    void legacyPriceRoutingAndSingleAvailabilityReadRemainUnchanged() throws Exception {
        var request = new SalesQuoteRequest(variant, 2, List.of(option), "fixture");
        Instant before = Instant.now();
        var result = mvc.perform(post("/internal/catalog/sales-quote").secure(true)
                .header("X-Internal-Secret", LEGACY_SECRET).header("X-Tenant-Id", TENANT)
                .header("X-Branch-Id", BRANCH).contentType("application/json")
                .content(JSON.writeValueAsString(request))).andExpect(status().isOk()).andReturn();
        assertFacts(result, before);
        assertThat(body(result).at("/data/prepAreaId").asText()).isEqualTo(prepArea.toString());
        assertSelectionThenAvailability();
        record("legacy-valid", result);
    }

    private MockHttpServletRequestBuilder v2(UUID bodyTenant, UUID bodyBranch, String bearer) throws Exception {
        var request = new QuoteV2Request(2, UUID.randomUUID(), bodyTenant, bodyBranch,
                variant, 2, List.of(option), "fixture");
        var builder = post("/internal/catalog/v2/sales-quote").secure(true)
                .header("X-Tenant-Id", TENANT).header("X-Branch-Id", BRANCH).contentType("application/json")
                .content(JSON.writeValueAsString(request));
        if (bearer != null) {
            builder.header("Authorization", "Bearer " + bearer);
        }
        return builder;
    }

    private void unavailable() {
        jdbc.update("insert into product_branch_settings(id,tenant_id,branch_id,product_id,is_available,"
                + "unavailable_reason,created_at,updated_at) values(?,?,?,?,false,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                UUID.randomUUID(), TENANT, BRANCH, product, UnavailableReason.OUT_OF_STOCK.name());
    }

    private void assertFacts(MvcResult result, Instant before) throws Exception {
        var data = body(result).path("data");
        var request = JSON.readTree(result.getRequest().getContentAsByteArray());
        if (request.has("schemaVersion")) {
            assertThat(data.path("schemaVersion").asInt()).isEqualTo(2);
            assertThat(data.path("requestId").asText()).isEqualTo(request.path("requestId").asText());
            assertThat(data.path("tenantId").asText()).isEqualTo(TENANT.toString());
            assertThat(data.path("branchId").asText()).isEqualTo(BRANCH.toString());
        }
        assertThat(data.path("variantId").asText()).isEqualTo(variant.toString());
        assertThat(data.path("unitPriceSnapshot").decimalValue()).isEqualByComparingTo("45001");
        assertThat(data.path("vatRate").decimalValue()).isEqualByComparingTo("8");
        assertThat(data.path("options").size()).isEqualTo(1);
        assertThat(data.at("/options/0/optionItemId").asText()).isEqualTo(option.toString());
        assertThat(data.at("/options/0/priceDeltaSnapshot").decimalValue()).isEqualByComparingTo("5001");
        assertThat(data.path("revision").asText()).startsWith("v");
        assertThat(Instant.parse(data.path("verifiedAt").asText()))
                .isBetween(before.minusSeconds(1), Instant.now().plusSeconds(1));
    }

    private void assertSelectionThenAvailability() {
        var observations = QuoteSqlInspector.observations();
        assertThat(availabilityReads()).isEqualTo(1);
        var availability = observations.stream().filter(SqlObservation::availability).findFirst().orElseThrow();
        assertThat(availability.active()).isFalse();
        assertThat(observations.getLast()).isEqualTo(availability);
        assertThat(observations).allSatisfy(observation -> assertThat(observation.sql()).startsWith("select "));
        var selection = observations.stream().filter(observation -> !observation.availability()).toList();
        assertThat(selection).isNotEmpty().allSatisfy(observation -> {
            assertThat(observation.active()).isTrue();
            assertThat(observation.readOnly()).isTrue();
            assertThat(observation.isolation()).isEqualTo(Connection.TRANSACTION_REPEATABLE_READ);
        });
    }

    private long availabilityReads() {
        return QuoteSqlInspector.observations().stream().filter(SqlObservation::availability).count();
    }

    private JsonNode body(MvcResult result) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsString());
    }

    private void record(String name, MvcResult result) throws Exception {
        CHARACTERIZATION.put(name, Map.of("status", result.getResponse().getStatus(),
                "queries", QuoteSqlInspector.observations(), "availabilityReads", availabilityReads()));
    }

    private static void writeRegistry() throws Exception {
        var bundle = Map.of("schemaVersion", 1, "validUntil", Instant.now().plusSeconds(240).toString(),
                "grants", List.of(grant("quote", QUOTE_TOKEN, "CATALOG_SALES_QUOTE"),
                        grant("other-purpose", OTHER_PURPOSE_TOKEN, "CATALOG_RECIPE_OWNER_READ")));
        JSON.writeValue(GRANTS.toFile(), bundle);
    }

    private static Map<String, Object> grant(String id, String bearer, String action) throws Exception {
        return Map.ofEntries(Map.entry("credentialId", id), Map.entry("serviceId", "order-service"),
                Map.entry("environment", "ar11-test"), Map.entry("audience", "catalog-service"),
                Map.entry("actions", List.of(action)), Map.entry("allowedScopes", List.of(
                        Map.of("tenantId", TENANT.toString(), "branchId", BRANCH.toString()))),
                Map.entry("notBefore", Instant.now().minusSeconds(60).toString()),
                Map.entry("expiresAt", Instant.now().plusSeconds(3600).toString()), Map.entry("enabled", true),
                Map.entry("grantRevision", "1"), Map.entry("verifier", HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(bearer.getBytes(StandardCharsets.US_ASCII)))));
    }

    private static String token() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static Path temporaryDirectory() {
        try {
            return Files.createTempDirectory("bf-ar11-");
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot create owned AR11 fixture directory", failure);
        }
    }

    public record SqlObservation(String sql, boolean availability, boolean active, boolean readOnly, Integer isolation) {}

    public static final class QuoteSqlInspector implements StatementInspector {
        private static final ThreadLocal<List<SqlObservation>> TRACE = new ThreadLocal<>();

        static void begin() {
            TRACE.set(new ArrayList<>());
        }

        static List<SqlObservation> observations() {
            var observations = TRACE.get();
            return observations == null ? List.of() : List.copyOf(observations);
        }

        static void end() {
            TRACE.remove();
        }

        @Override
        public String inspect(String sql) {
            var trace = TRACE.get();
            if (trace != null) {
                trace.add(new SqlObservation(sql, sql.contains("product_branch_settings"),
                        TransactionSynchronizationManager.isActualTransactionActive(),
                        TransactionSynchronizationManager.isCurrentTransactionReadOnly(),
                        TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()));
            }
            return sql;
        }
    }
}
