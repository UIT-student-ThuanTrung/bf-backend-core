package com.bf.recipe.versioned;

import static com.bf.recipe.versioned.RecipeApi.LineRequest;
import static com.bf.recipe.versioned.RecipeApi.OptionAction;
import static com.bf.recipe.versioned.RecipeApi.OptionGroupPolicy;
import static com.bf.recipe.versioned.RecipeApi.OptionImpact;
import static com.bf.recipe.versioned.RecipeApi.OptionRule;
import static com.bf.recipe.versioned.RecipeApi.PublishRequest;
import static com.bf.recipe.versioned.RecipeApi.QuantityReplacement;
import static com.bf.recipe.versioned.RecipeOwnerType.INGREDIENT;
import static com.bf.recipe.versioned.RecipeOwnerType.OPTION_ITEM;
import static com.bf.recipe.versioned.RecipeOwnerType.PRODUCT_VARIANT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bf.recipe.client.InventoryIntegrationClient;
import com.bf.recipe.client.dto.RawMaterialDto;
import com.bf.recipe.exception.ServiceUnavailableException;
import com.bf.recipe.security.AccessVerificationClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

@SpringBootTest(properties = "INVENTORY_RECIPE_SECRET=test-production-reader-only")
@Import(VersionedRecipeIntegrationTest.SignedFixtureConfig.class)
class VersionedRecipeIntegrationTest {
    private static final RSAKey FIXTURE_KEY = fixtureKey();
    private final Set<String> admissions = ConcurrentHashMap.newKeySet();
    @MockitoBean AccessVerificationClient accessAuthority;

    private static RSAKey fixtureKey() {
        try {
            return new RSAKeyGenerator(2048).generate();
        } catch (Exception failure) {
            throw new IllegalStateException("Synthetic fixture key failed", failure);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class SignedFixtureConfig {
        @Bean
        @Primary
        JwtDecoder signedFixtureDecoder() throws Exception {
            return NimbusJwtDecoder.withPublicKey(FIXTURE_KEY.toRSAPublicKey()).build();
        }
    }

    private void configureAuthority() {
        // A single request-bound registration authorizes only this fixture request.
        // Unknown tokens, contexts and replays are denied. Actual PostgreSQL is a separate gate.
        doAnswer(
                        call -> {
                            String token = call.getArgument(0),
                                    method = call.getArgument(1),
                                    path = call.getArgument(2);
                            if (!admissions.remove(token + "\n" + method + "\n" + path)) {
                                throw new AccessVerificationClient.Denied(401);
                            }
                            return System.nanoTime() + 1_000_000_000L;
                        })
                .when(accessAuthority)
                .verifyUntil(anyString(), anyString(), anyString());
    }

    private RequestPostProcessor signed(UUID scopedTenant, String role) {
        return request -> {
            try {
                Instant now = Instant.now();
                var claims =
                        new JWTClaimsSet.Builder()
                                .issuer("bf-auth-service")
                                .subject(UUID.randomUUID().toString())
                                .jwtID(UUID.randomUUID().toString())
                                .issueTime(Date.from(now))
                                .expirationTime(Date.from(now.plusSeconds(300)))
                                .claim("access_version", 1L)
                                .claim("security_revision", 0L)
                                .claim("tenant_revision", 0L)
                                .claim("access_profile", "STAFF")
                                .claim("tenant_id", scopedTenant.toString())
                                .claim("role", role);
                var token = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
                token.sign(new RSASSASigner(FIXTURE_KEY));
                String bearer = token.serialize();
                admissions.add(
                        bearer + "\n" + request.getMethod() + "\n" + request.getRequestURI());
                request.addHeader("Authorization", "Bearer " + bearer);
                return request;
            } catch (Exception failure) {
                throw new IllegalStateException("Cannot sign synthetic fixture", failure);
            }
        };
    }

    @Test
    void headerOnlyHumanRecipeAdmissionIsDenied() throws Exception {
        mvc.perform(
                        get("/api/v1/recipes/products/" + UUID.randomUUID())
                                .header("X-Tenant-Id", UUID.randomUUID().toString())
                                .header("X-User-Role", "OWNER"))
                .andExpect(status().isUnauthorized());
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        String url = System.getenv("INVENTORY_TEST_JDBC_URL");
        if (url != null) {
            properties.add(
                    "spring.datasource.url", () -> url + "?currentSchema=recipe_uc07_app_test");
            properties.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
            properties.add(
                    "spring.datasource.username", () -> System.getenv("INVENTORY_TEST_DB_USER"));
            properties.add(
                    "spring.datasource.password",
                    () -> System.getenv("INVENTORY_TEST_DB_PASSWORD"));
            properties.add("spring.flyway.enabled", () -> true);
            properties.add("spring.flyway.schemas", () -> "recipe_uc07_app_test");
            properties.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired VersionedRecipeRepository recipes;
    @Autowired RecipeLineRepository lines;
    @MockitoBean RecipeOwnerClient catalog;
    @MockitoBean InventoryIntegrationClient inventory;
    MockMvc mvc;
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    UUID tenant, variant, topping, material, toppingGroup;
    final Instant past = Instant.parse("2026-01-01T00:00:00Z");

    @BeforeEach
    void setup() {
        configureAuthority();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        tenant = UUID.randomUUID();
        variant = UUID.randomUUID();
        topping = UUID.randomUUID();
        material = UUID.randomUUID();
        toppingGroup = UUID.randomUUID();
        groups();
        when(catalog.get(OPTION_ITEM, topping))
                .thenReturn(
                        new RecipeOwnerClient.Owner(OPTION_ITEM, topping, null, true, List.of()));
        when(inventory.getRawMaterialByIdOrThrow(material))
                .thenReturn(new RawMaterialDto(material, "TEA", "Tea", "kg", null, null));
    }

    String path(RecipeOwnerType type, UUID id) {
        return "/api/v1/recipes/owners/" + type + "/" + id;
    }

    LineRequest line(String qty, String waste) {
        return new LineRequest(material, new BigDecimal(qty), "g", new BigDecimal(waste), null);
    }

    ResultActions publish(
            RecipeOwnerType type, UUID id, Instant effective, List<LineRequest> items, String role)
            throws Exception {
        return publishRequest(type, id, new PublishRequest(effective, items), role);
    }

    ResultActions publishRequest(RecipeOwnerType type, UUID id, PublishRequest request, String role)
            throws Exception {
        return mvc.perform(
                post(path(type, id) + "/versions")
                        .header("X-Tenant-Id", tenant)
                        .with(signed(tenant, role))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(request)));
    }

    void groups(RecipeOwnerClient.OptionGroup... definitions) {
        var all = new ArrayList<>(List.of(definitions));
        if (all.stream()
                .flatMap(g -> g.options().stream())
                .noneMatch(o -> o.optionItemId().equals(topping))) {
            all.add(group(toppingGroup, "MULTI", 0, 3, false, topping));
        }
        when(catalog.get(PRODUCT_VARIANT, variant))
                .thenReturn(
                        new RecipeOwnerClient.Owner(
                                PRODUCT_VARIANT,
                                variant,
                                UUID.randomUUID(),
                                true,
                                List.of(topping),
                                all));
    }

    RecipeOwnerClient.OptionGroup group(
            UUID id, String selection, int min, int max, boolean required, UUID... ids) {
        return new RecipeOwnerClient.OptionGroup(
                id,
                selection,
                min,
                max,
                required,
                Arrays.stream(ids)
                        .map(option -> new RecipeOwnerClient.Option(option, option.equals(topping)))
                        .toList());
    }

    OptionRule set(UUID option, String qty) {
        return new OptionRule(
                option,
                OptionAction.SET_QUANTITIES,
                List.of(new QuantityReplacement(material, new BigDecimal(qty), "g")));
    }

    OptionRule unchanged(UUID option) {
        return new OptionRule(option, OptionAction.NO_CHANGE, List.of());
    }

    PublishRequest configured(List<LineRequest> base, OptionGroupPolicy... policies) {
        return new PublishRequest(past, base, List.of(policies));
    }

    OptionGroupPolicy adjusts(UUID group, OptionRule... rules) {
        return new OptionGroupPolicy(group, OptionImpact.ADJUSTS_BASE, List.of(rules));
    }

    String preview(UUID... selected) {
        return "/api/v1/recipes/variants/"
                + variant
                + "/deductions?quantity=3&optionItemIds="
                + Arrays.stream(selected).map(UUID::toString).collect(Collectors.joining(","));
    }

    ResultActions read(String url, UUID scopedTenant, String role) throws Exception {
        return mvc.perform(
                get(url).header("X-Tenant-Id", scopedTenant).with(signed(scopedTenant, role)));
    }

    @Test
    void sizeAndSelectedToppingAggregateWasteInStockUnits() throws Exception {
        publish(PRODUCT_VARIANT, variant, past, List.of(line("30", "10")), "MANAGER")
                .andExpect(status().isOk());
        publish(OPTION_ITEM, topping, past, List.of(line("40", "0")), "OWNER")
                .andExpect(status().isOk());
        read(
                        "/api/v1/recipes/variants/"
                                + variant
                                + "/deductions?quantity=3&optionItemIds="
                                + topping,
                        tenant,
                        "CASHIER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.recipes.length()").value(2))
                .andExpect(jsonPath("$.data.deductions[0].totalStockDeduction").value(0.219))
                .andExpect(jsonPath("$.data.deductions[0].stockUnit").value("kg"));
        read("/api/v1/recipes/variants/" + variant + "/deductions?quantity=3", tenant, "CASHIER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deductions[0].totalStockDeduction").value(0.099));
        verify(inventory, times(2)).getRawMaterialByIdOrThrow(material);
        verifyNoMoreInteractions(
                inventory); // Preview never asks Inventory to mutate or reserve stock.
    }

    @Test
    void historyAndScheduledVersionPreserveOldFormulaAndSnapshot() throws Exception {
        publish(PRODUCT_VARIANT, variant, past, List.of(line("30", "0")), "OWNER")
                .andExpect(status().isOk());
        publish(
                        PRODUCT_VARIANT,
                        variant,
                        Instant.parse("2099-01-01T00:00:00Z"),
                        List.of(line("60", "0")),
                        "OWNER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2));
        read(path(PRODUCT_VARIANT, variant), tenant, "KITCHEN")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(1));
        read(path(PRODUCT_VARIANT, variant) + "?at=2099-01-01T00:00:00Z", tenant, "OWNER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2));
        read(path(PRODUCT_VARIANT, variant) + "/versions", tenant, "MANAGER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[1].lines[0].quantity").value(30));
        reset(inventory);
        read(
                        "/api/v1/recipes/variants/"
                                + variant
                                + "/deductions?at=2026-02-01T00:00:00Z",
                        tenant,
                        "CASHIER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deductions[0].totalStockDeduction").value(0.03));
        verifyNoInteractions(inventory);
    }

    @Test
    void sizesAndTenantsAreIsolated() throws Exception {
        publish(PRODUCT_VARIANT, variant, past, List.of(line("30", "0")), "OWNER")
                .andExpect(status().isOk());
        read(path(PRODUCT_VARIANT, UUID.randomUUID()), tenant, "OWNER")
                .andExpect(status().isNotFound());
        read(path(PRODUCT_VARIANT, variant), UUID.randomUUID(), "OWNER")
                .andExpect(status().isNotFound());
        read(path(PRODUCT_VARIANT, variant) + "/versions", UUID.randomUUID(), "OWNER")
                .andExpect(jsonPath("$.data.length()").value(0));
        UUID other = UUID.randomUUID();
        String url = "/api/v1/recipes/variants/" + variant + "/deductions?quantity=1";
        read(url, other, "CASHIER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deductions.length()").value(0));
        mvc.perform(
                        post(path(PRODUCT_VARIANT, variant) + "/versions")
                                .header("X-Tenant-Id", other)
                                .with(signed(other, "OWNER"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        json.writeValueAsString(
                                                new PublishRequest(
                                                        past, List.of(line("80", "0"))))))
                .andExpect(status().isOk());
        read(url, other, "CASHIER")
                .andExpect(jsonPath("$.data.deductions[0].totalStockDeduction").value(0.08));
        read(url, tenant, "CASHIER")
                .andExpect(jsonPath("$.data.deductions[0].totalStockDeduction").value(0.03));
    }

    @Test
    void missingFormulaWarnsInsteadOfBlockingPreview() throws Exception {
        read(
                        "/api/v1/recipes/variants/"
                                + variant
                                + "/deductions?optionItemIds="
                                + topping,
                        tenant,
                        "CASHIER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.warnings.length()").value(2))
                .andExpect(jsonPath("$.data.deductions.length()").value(0));
    }

    @Test
    void rejectsDuplicatesAndInvalidPrecisionWithoutCreatingHistory() throws Exception {
        publish(PRODUCT_VARIANT, variant, past, List.of(line("30", "0"), line("40", "0")), "OWNER")
                .andExpect(status().isConflict());
        publish(PRODUCT_VARIANT, variant, past, List.of(line("0.0001", "0")), "OWNER")
                .andExpect(status().isBadRequest());
        publish(PRODUCT_VARIANT, variant, past, List.of(line("30", "101")), "OWNER")
                .andExpect(status().isBadRequest());
        publish(PRODUCT_VARIANT, variant, past, List.of(), "OWNER")
                .andExpect(status().isBadRequest());
        read(path(PRODUCT_VARIANT, variant) + "/versions", tenant, "OWNER")
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void dependencyFailureLeavesPreviousVersionIntact() throws Exception {
        publish(PRODUCT_VARIANT, variant, past, List.of(line("30", "0")), "OWNER")
                .andExpect(status().isOk());
        when(inventory.getRawMaterialByIdOrThrow(material))
                .thenThrow(new ServiceUnavailableException("offline"));
        publish(PRODUCT_VARIANT, variant, null, List.of(line("40", "0")), "OWNER")
                .andExpect(status().isServiceUnavailable());
        read(path(PRODUCT_VARIANT, variant) + "/versions", tenant, "OWNER")
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void rejectsForeignOrDuplicateToppings() throws Exception {
        read(
                        "/api/v1/recipes/variants/"
                                + variant
                                + "/deductions?optionItemIds="
                                + UUID.randomUUID(),
                        tenant,
                        "CASHIER")
                .andExpect(status().isBadRequest());
        read("/api/v1/recipes/variants/" + variant + "/deductions?quantity=0", tenant, "CASHIER")
                .andExpect(status().isBadRequest());
        read(
                        "/api/v1/recipes/variants/"
                                + variant
                                + "/deductions?optionItemIds="
                                + topping
                                + ","
                                + topping,
                        tenant,
                        "CASHIER")
                .andExpect(status().isBadRequest());
    }

    @Test
    void onlyOwnerAndManagerMayPublish() throws Exception {
        for (String role : List.of("STOREKEEPER", "KITCHEN", "CASHIER")) {
            publish(PRODUCT_VARIANT, variant, null, List.of(line("30", "0")), role)
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get(path(PRODUCT_VARIANT, variant))).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsHiddenMaterialsAndIncompatibleUnits() throws Exception {
        when(inventory.getRawMaterialByIdOrThrow(material))
                .thenReturn(new RawMaterialDto(material, "X", "X", "l", null, null));
        publish(PRODUCT_VARIANT, variant, null, List.of(line("30", "0")), "OWNER")
                .andExpect(status().isUnprocessableEntity());
        when(inventory.getRawMaterialByIdOrThrow(material))
                .thenReturn(new RawMaterialDto(material, "X", "X", "kg", null, null, false));
        publish(PRODUCT_VARIANT, variant, null, List.of(line("30", "0")), "OWNER")
                .andExpect(status().isBadRequest());
    }

    @Test
    void adjustmentChangesOnlyBaseBeforeWasteAndPreservesSameIngredientInTopping()
            throws Exception {
        UUID groupId = UUID.randomUUID(), less = UUID.randomUUID(), normal = UUID.randomUUID();
        groups(
                group(groupId, "SINGLE", 1, 1, true, less, normal),
                group(UUID.randomUUID(), "MULTI", 0, 3, false, topping));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(
                                List.of(line("30", "10")),
                                adjusts(groupId, set(less, "10"), unchanged(normal))),
                        "MANAGER")
                .andExpect(status().isOk());
        publish(OPTION_ITEM, topping, past, List.of(line("40", "0")), "OWNER")
                .andExpect(status().isOk());
        read(preview(less, topping), tenant, "CASHIER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deductions[0].totalStockDeduction").value(0.153));
        read(preview(normal), tenant, "CASHIER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deductions[0].totalStockDeduction").value(0.099));
        read(path(PRODUCT_VARIANT, variant), tenant, "OWNER")
                .andExpect(jsonPath("$.data.lines[0].quantity").value(30))
                .andExpect(jsonPath("$.data.optionPolicies[0].impact").value("ADJUSTS_BASE"));
    }

    @Test
    void zeroReplacementOmitsBaseIngredientWithoutRemovingTopping() throws Exception {
        UUID g = UUID.randomUUID(), none = UUID.randomUUID();
        groups(group(g, "SINGLE", 0, 1, false, none));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(List.of(line("30", "0")), adjusts(g, set(none, "0"))),
                        "OWNER")
                .andExpect(status().isOk());
        publish(OPTION_ITEM, topping, past, List.of(line("40", "0")), "OWNER")
                .andExpect(status().isOk());
        read(preview(none), tenant, "CASHIER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deductions.length()").value(0))
                .andExpect(jsonPath("$.data.warnings.length()").value(0));
        read(preview(none, topping), tenant, "CASHIER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deductions[0].totalStockDeduction").value(0.12));
    }

    @Test
    void oneOptionMayChangeMultipleIngredientsAndConvertsReplacementUnits() throws Exception {
        UUID g = UUID.randomUUID(), less = UUID.randomUUID(), milk = UUID.randomUUID();
        groups(group(g, "SINGLE", 0, 1, false, less));
        when(inventory.getRawMaterialByIdOrThrow(milk))
                .thenReturn(new RawMaterialDto(milk, "MILK", "Milk", "l", null, null));
        var rule =
                new OptionRule(
                        less,
                        OptionAction.SET_QUANTITIES,
                        List.of(
                                new QuantityReplacement(material, new BigDecimal("0.010"), "kg"),
                                new QuantityReplacement(milk, new BigDecimal("50"), "ml")));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(
                                List.of(
                                        line("30", "0"),
                                        new LineRequest(
                                                milk,
                                                new BigDecimal("150"),
                                                "ml",
                                                BigDecimal.ZERO,
                                                null)),
                                adjusts(g, rule)),
                        "OWNER")
                .andExpect(status().isOk());
        var data =
                json.readTree(
                                read(preview(less), tenant, "CASHIER")
                                        .andExpect(status().isOk())
                                        .andReturn()
                                        .getResponse()
                                        .getContentAsString())
                        .path("data")
                        .path("deductions");
        var totals = new HashMap<String, BigDecimal>();
        data.forEach(
                item ->
                        totals.put(
                                item.path("ingredientId").asText(),
                                item.path("totalStockDeduction").decimalValue()));
        assertThat(totals.get(material.toString())).isEqualByComparingTo("0.0300");
        assertThat(totals.get(milk.toString())).isEqualByComparingTo("0.1500");
    }

    @Test
    void requiresCompleteExplicitPoliciesAndValidTargets() throws Exception {
        UUID g = UUID.randomUUID(), less = UUID.randomUUID(), normal = UUID.randomUUID();
        groups(group(g, "SINGLE", 0, 1, false, less, normal));
        publish(PRODUCT_VARIANT, variant, past, List.of(line("30", "0")), "OWNER")
                .andExpect(status().isBadRequest());
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(List.of(line("30", "0")), adjusts(g, set(less, "10"))),
                        "OWNER")
                .andExpect(status().isBadRequest());
        var foreign =
                new OptionRule(
                        less,
                        OptionAction.SET_QUANTITIES,
                        List.of(new QuantityReplacement(UUID.randomUUID(), BigDecimal.ZERO, "g")));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(
                                List.of(line("30", "0")), adjusts(g, foreign, unchanged(normal))),
                        "OWNER")
                .andExpect(status().isBadRequest());
        var negative = set(less, "-1");
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(
                                List.of(line("30", "0")), adjusts(g, negative, unchanged(normal))),
                        "OWNER")
                .andExpect(status().isBadRequest());
        var incompatible =
                new OptionRule(
                        less,
                        OptionAction.SET_QUANTITIES,
                        List.of(new QuantityReplacement(material, BigDecimal.ONE, "ml")));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(
                                List.of(line("30", "0")),
                                adjusts(g, incompatible, unchanged(normal))),
                        "OWNER")
                .andExpect(status().isUnprocessableEntity());
        read(path(PRODUCT_VARIANT, variant) + "/versions", tenant, "OWNER")
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void rejectsSimultaneousWritersButAllowsExclusiveAndIndependentRules() throws Exception {
        UUID g = UUID.randomUUID(),
                a = UUID.randomUUID(),
                b = UUID.randomUUID(),
                other = UUID.randomUUID();
        groups(group(g, "MULTI", 0, 2, false, a, b));
        var request = configured(List.of(line("30", "0")), adjusts(g, set(a, "10"), set(b, "20")));
        publishRequest(PRODUCT_VARIANT, variant, request, "OWNER")
                .andExpect(status().isBadRequest());
        groups(group(g, "SINGLE", 0, 1, false, a, b));
        publishRequest(PRODUCT_VARIANT, variant, request, "OWNER").andExpect(status().isOk());
        groups(group(g, "SINGLE", 0, 1, false, a), group(other, "SINGLE", 0, 1, false, b));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(
                                List.of(line("30", "0")),
                                adjusts(g, set(a, "10")),
                                adjusts(other, set(b, "20"))),
                        "OWNER")
                .andExpect(status().isBadRequest());
    }

    @Test
    void enforcesSelectionLimitsWithoutAutomaticallyChoosingDefaults() throws Exception {
        UUID g = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
        groups(group(g, "SINGLE", 1, 1, true, a, b));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(
                                List.of(line("30", "0")), adjusts(g, set(a, "10"), unchanged(b))),
                        "OWNER")
                .andExpect(status().isOk());
        read("/api/v1/recipes/variants/" + variant + "/deductions", tenant, "CASHIER")
                .andExpect(status().isBadRequest());
        read(preview(a, b), tenant, "CASHIER").andExpect(status().isBadRequest());
        // A later Catalog edit cannot make two old mutually exclusive recipe rules execute
        // together.
        groups(group(g, "MULTI", 0, 2, false, a, b));
        read(preview(a, b), tenant, "CASHIER").andExpect(status().isBadRequest());
    }

    @Test
    void oldFormulaWithNewOptionWarnsAndExcludesBaseInsteadOfUsingStandardAmount()
            throws Exception {
        publish(PRODUCT_VARIANT, variant, past, List.of(line("30", "0")), "OWNER")
                .andExpect(status().isOk());
        publish(OPTION_ITEM, topping, past, List.of(line("40", "0")), "OWNER")
                .andExpect(status().isOk());
        UUID g = UUID.randomUUID(), less = UUID.randomUUID();
        groups(group(g, "SINGLE", 0, 1, false, less));
        read(preview(less, topping), tenant, "CASHIER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.warnings.length()").value(1))
                .andExpect(jsonPath("$.data.recipes.length()").value(1))
                .andExpect(jsonPath("$.data.deductions[0].totalStockDeduction").value(0.12));
    }

    @Test
    void explicitDisplayOnlyDoesNotSilentlyCoverNewOptions() throws Exception {
        UUID g = UUID.randomUUID(), note = UUID.randomUUID(), newOption = UUID.randomUUID();
        groups(group(g, "SINGLE", 0, 1, false, note));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(
                                List.of(line("30", "0")),
                                new OptionGroupPolicy(g, OptionImpact.DISPLAY_ONLY, List.of())),
                        "OWNER")
                .andExpect(status().isOk());
        read(preview(note), tenant, "CASHIER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.warnings.length()").value(0))
                .andExpect(jsonPath("$.data.deductions[0].totalStockDeduction").value(0.09));
        groups(group(g, "SINGLE", 0, 1, false, note, newOption));
        read(preview(newOption), tenant, "CASHIER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.warnings.length()").value(1))
                .andExpect(jsonPath("$.data.deductions.length()").value(0));
    }

    @Test
    void adjustmentHistoryAndScheduledVersionsRemainIndependent() throws Exception {
        UUID g = UUID.randomUUID(), less = UUID.randomUUID();
        groups(group(g, "SINGLE", 0, 1, false, less));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(List.of(line("30", "0")), adjusts(g, set(less, "10"))),
                        "OWNER")
                .andExpect(status().isOk());
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        new PublishRequest(
                                Instant.parse("2099-01-01T00:00:00Z"),
                                List.of(line("40", "0")),
                                List.of(adjusts(g, set(less, "15")))),
                        "OWNER")
                .andExpect(status().isOk());
        read(preview(less), tenant, "CASHIER")
                .andExpect(jsonPath("$.data.deductions[0].totalStockDeduction").value(0.03));
        read(preview(less) + "&at=2099-01-01T00:00:00Z", tenant, "CASHIER")
                .andExpect(jsonPath("$.data.deductions[0].totalStockDeduction").value(0.045));
        read(path(PRODUCT_VARIANT, variant) + "/versions", tenant, "OWNER")
                .andExpect(
                        jsonPath("$.data[1].optionPolicies[0].options[0].replacements[0].quantity")
                                .value(10));
    }

    @Test
    void simultaneousOptionsMayAdjustIndependentIngredients() throws Exception {
        UUID g = UUID.randomUUID(),
                a = UUID.randomUUID(),
                b = UUID.randomUUID(),
                second = UUID.randomUUID();
        groups(group(g, "MULTI", 0, 2, false, a, b));
        when(inventory.getRawMaterialByIdOrThrow(second))
                .thenReturn(new RawMaterialDto(second, "OTHER", "Other", "kg", null, null));
        var secondRule =
                new OptionRule(
                        b,
                        OptionAction.SET_QUANTITIES,
                        List.of(new QuantityReplacement(second, new BigDecimal("20"), "g")));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(
                                List.of(
                                        line("30", "0"),
                                        new LineRequest(
                                                second,
                                                new BigDecimal("40"),
                                                "g",
                                                BigDecimal.ZERO,
                                                null)),
                                adjusts(g, set(a, "10"), secondRule)),
                        "OWNER")
                .andExpect(status().isOk());
        var data =
                json.readTree(
                        read(preview(a, b), tenant, "CASHIER")
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsString());
        assertThat(data.path("data").path("deductions").size()).isEqualTo(2);
        assertThat(data.path("data").path("warnings").size()).isZero();
    }

    @Test
    void cannotAttachBaseAdjustmentsToToppingRecipe() throws Exception {
        publishRequest(
                        OPTION_ITEM,
                        topping,
                        configured(
                                List.of(line("40", "0")),
                                adjusts(UUID.randomUUID(), set(UUID.randomUUID(), "10"))),
                        "OWNER")
                .andExpect(status().isBadRequest());
    }

    @Test
    void malformedPoliciesAreRejectedWithoutCreatingVersions() throws Exception {
        UUID g = UUID.randomUUID(), a = UUID.randomUUID();
        groups(group(g, "SINGLE", 0, 1, false, a));
        var duplicate =
                new OptionRule(
                        a,
                        OptionAction.SET_QUANTITIES,
                        List.of(
                                new QuantityReplacement(material, BigDecimal.ONE, "g"),
                                new QuantityReplacement(material, BigDecimal.TEN, "g")));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(List.of(line("30", "0")), adjusts(g, duplicate)),
                        "OWNER")
                .andExpect(status().isBadRequest());
        var noChangeWithData =
                new OptionRule(
                        a,
                        OptionAction.NO_CHANGE,
                        List.of(new QuantityReplacement(material, BigDecimal.ONE, "g")));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(List.of(line("30", "0")), adjusts(g, noChangeWithData)),
                        "OWNER")
                .andExpect(status().isBadRequest());
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(
                                List.of(line("30", "0")),
                                adjusts(
                                        g,
                                        new OptionRule(a, OptionAction.SET_QUANTITIES, List.of()))),
                        "OWNER")
                .andExpect(status().isBadRequest());
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(
                                List.of(line("30", "0")),
                                adjusts(g, set(a, "10")),
                                adjusts(g, set(a, "20"))),
                        "OWNER")
                .andExpect(status().isBadRequest());
    }

    @Test
    void optionalGroupCanBeAbsentButMustMeetMinimumWhenSelected() throws Exception {
        UUID g = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
        groups(group(g, "MULTI", 2, 2, false, a, b));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(
                                List.of(line("30", "0")),
                                new OptionGroupPolicy(g, OptionImpact.DISPLAY_ONLY, List.of())),
                        "OWNER")
                .andExpect(status().isOk());
        read("/api/v1/recipes/variants/" + variant + "/deductions", tenant, "CASHIER")
                .andExpect(status().isOk());
        read(preview(a), tenant, "CASHIER").andExpect(status().isBadRequest());
        read(preview(a, b), tenant, "CASHIER").andExpect(status().isOk());
    }

    @Test
    void classificationChangeRequiresRepublishingInsteadOfReinterpretingOldRule() throws Exception {
        UUID g = UUID.randomUUID(), option = UUID.randomUUID();
        groups(group(g, "SINGLE", 0, 1, false, option));
        publishRequest(
                        PRODUCT_VARIANT,
                        variant,
                        configured(List.of(line("30", "0")), adjusts(g, set(option, "10"))),
                        "OWNER")
                .andExpect(status().isOk());
        var changed =
                new RecipeOwnerClient.OptionGroup(
                        g,
                        "SINGLE",
                        0,
                        1,
                        false,
                        List.of(new RecipeOwnerClient.Option(option, true)));
        when(catalog.get(PRODUCT_VARIANT, variant))
                .thenReturn(
                        new RecipeOwnerClient.Owner(
                                PRODUCT_VARIANT,
                                variant,
                                UUID.randomUUID(),
                                true,
                                List.of(option),
                                List.of(changed)));
        when(catalog.get(OPTION_ITEM, option))
                .thenReturn(
                        new RecipeOwnerClient.Owner(OPTION_ITEM, option, null, true, List.of()));
        read(preview(option), tenant, "CASHIER").andExpect(status().isBadRequest());
    }

    void semi(UUID id) {
        when(inventory.getRawMaterialByIdOrThrow(id))
                .thenReturn(
                        new RawMaterialDto(
                                id, "PREP", "Prepared", "g", null, null, true, "SEMI_FINISHED"));
    }

    PublishRequest productionRequest(UUID component, Instant at) {
        return new PublishRequest(
                at,
                List.of(
                        new LineRequest(
                                component, new BigDecimal("100"), "g", BigDecimal.ZERO, null)),
                List.of(),
                new BigDecimal("1000"),
                "g");
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(
            named = "INVENTORY_TEST_JDBC_URL",
            matches = ".+")
    void productionRecipeRequiresYieldAndRejectsDirectAndIndirectCycles() throws Exception {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        semi(a);
        semi(b);
        publishRequest(INGREDIENT, a, productionRequest(material, past), "OWNER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outputQuantity").value(1000));
        publishRequest(INGREDIENT, a, productionRequest(a, past), "OWNER")
                .andExpect(status().isBadRequest());
        publishRequest(INGREDIENT, a, productionRequest(b, past), "OWNER")
                .andExpect(status().isOk());
        publishRequest(INGREDIENT, b, productionRequest(a, past), "OWNER")
                .andExpect(status().isBadRequest());
        publish(INGREDIENT, a, past, List.of(line("30", "0")), "OWNER")
                .andExpect(status().isBadRequest());
        publishRequest(INGREDIENT, material, productionRequest(a, past), "OWNER")
                .andExpect(status().isBadRequest());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(
            named = "INVENTORY_TEST_JDBC_URL",
            matches = ".+")
    void productionDepthAndFutureCyclesAreValidatedBeforePublish() throws Exception {
        UUID a = UUID.randomUUID(),
                b = UUID.randomUUID(),
                c = UUID.randomUUID(),
                d = UUID.randomUUID();
        for (UUID id : List.of(a, b, c, d)) {
            semi(id);
        }
        publishRequest(INGREDIENT, d, productionRequest(material, past), "OWNER")
                .andExpect(status().isOk());
        publishRequest(INGREDIENT, c, productionRequest(d, past), "OWNER")
                .andExpect(status().isOk());
        publishRequest(INGREDIENT, b, productionRequest(c, past), "OWNER")
                .andExpect(status().isOk());
        publishRequest(INGREDIENT, a, productionRequest(b, past), "OWNER")
                .andExpect(status().isBadRequest());
        UUID x = UUID.randomUUID(), y = UUID.randomUUID();
        semi(x);
        semi(y);
        publishRequest(
                        INGREDIENT,
                        y,
                        productionRequest(x, Instant.parse("2099-01-01T00:00:00Z")),
                        "OWNER")
                .andExpect(status().isOk());
        publishRequest(INGREDIENT, x, productionRequest(y, past), "OWNER")
                .andExpect(status().isBadRequest());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(
            named = "INVENTORY_TEST_JDBC_URL",
            matches = ".+")
    void internalProductionReadUsesDedicatedCredentialAndTenant() throws Exception {
        UUID id = UUID.randomUUID();
        semi(id);
        var created =
                json.readTree(
                        publishRequest(INGREDIENT, id, productionRequest(material, past), "OWNER")
                                .andExpect(status().isOk())
                                .andReturn()
                                .getResponse()
                                .getContentAsString());
        String path =
                "/internal/recipes/production/" + created.path("data").path("recipeId").asText();
        mvc.perform(get(path).header("X-Tenant-Id", tenant)).andExpect(status().isUnauthorized());
        mvc.perform(
                        get(path)
                                .header("X-Tenant-Id", tenant)
                                .header("X-Internal-Secret", "wrong-test-only"))
                .andExpect(status().isUnauthorized());
        mvc.perform(
                        get(path)
                                .header("X-Tenant-Id", tenant)
                                .header("X-Internal-Secret", "test-production-reader-only"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ownerType").value("INGREDIENT"));
        mvc.perform(
                        get(path)
                                .header("X-Tenant-Id", UUID.randomUUID())
                                .header("X-Internal-Secret", "test-production-reader-only"))
                .andExpect(status().isNotFound());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(
            named = "INVENTORY_TEST_JDBC_URL",
            matches = ".+")
    void concurrentProductionPublishesCannotCommitAMutualCycle() throws Exception {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        semi(a);
        semi(b);
        var barrier = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first =
                    workers.submit(
                            () -> {
                                barrier.await();
                                return publishRequest(
                                                INGREDIENT, a, productionRequest(b, past), "OWNER")
                                        .andReturn()
                                        .getResponse()
                                        .getStatus();
                            });
            var second =
                    workers.submit(
                            () -> {
                                barrier.await();
                                return publishRequest(
                                                INGREDIENT, b, productionRequest(a, past), "OWNER")
                                        .andReturn()
                                        .getResponse()
                                        .getStatus();
                            });
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(200, 400);
        }
    }
}
