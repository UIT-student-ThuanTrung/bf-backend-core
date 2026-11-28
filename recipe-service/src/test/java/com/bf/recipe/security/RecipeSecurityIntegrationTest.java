package com.bf.recipe.security;

import com.bf.recipe.security.AccessVerificationClient;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import java.time.Instant;
import java.util.Date;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;


import com.bf.common.multitenancy.TenantContextHolder;
import static org.assertj.core.api.Assertions.assertThat;
import com.bf.recipe.dto.RecipeDetailDto;
import com.bf.recipe.dto.SaveRecipeRequest;
import com.bf.recipe.dto.RecipeItemRequest;
import com.bf.recipe.service.RecipeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.security.oauth2.jwt.JwtException;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@DisplayName("Security Integration Test: Spring Security Resource Server & RBAC")
@Import(RecipeSecurityIntegrationTest.SignedFixtureConfig.class)
class RecipeSecurityIntegrationTest {
    private static final RSAKey FIXTURE_KEY = fixtureKey();
    private final Set<String> admissions = ConcurrentHashMap.newKeySet();
    @MockitoBean AccessVerificationClient accessAuthority;
    @MockitoSpyBean(name="signedFixtureDecoder") JwtDecoder fixtureDecoder;
    private static RSAKey fixtureKey() {
        try { return new RSAKeyGenerator(2048).generate(); }
        catch(Exception failure) { throw new IllegalStateException("Synthetic fixture key failed",failure); }
    }
    @TestConfiguration(proxyBeanMethods=false)
    static class SignedFixtureConfig {
        @Bean @Primary JwtDecoder signedFixtureDecoder() throws Exception {
            return NimbusJwtDecoder.withPublicKey(FIXTURE_KEY.toRSAPublicKey()).build();
        }
    }
    private void configureAuthority() {
        // A single request-bound registration authorizes only this fixture request.
        // Unknown tokens, contexts and replays are denied. Actual PostgreSQL is a separate gate.
        doAnswer(call -> {
            String token=call.getArgument(0),method=call.getArgument(1),path=call.getArgument(2);
            if(!admissions.remove(token+"\n"+method+"\n"+path)) throw new AccessVerificationClient.Denied(401);
            return System.nanoTime()+1_000_000_000L;
        }).when(accessAuthority).verifyUntil(anyString(),anyString(),anyString());
    }
    private RequestPostProcessor signed(UUID scopedTenant,String role) {
        return request -> {
            try {
                Instant now=Instant.now();
                var claims=new JWTClaimsSet.Builder().issuer("bf-auth-service").subject(UUID.randomUUID().toString())
                        .jwtID(UUID.randomUUID().toString()).issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300)))
                        .claim("access_version",1L).claim("security_revision",0L).claim("tenant_revision",0L)
                        .claim("access_profile","STAFF").claim("tenant_id",scopedTenant.toString())
                        .claim("branch_id","22222222-2222-2222-2222-222222222222").claim("role",role);
                var token=new SignedJWT(new JWSHeader(JWSAlgorithm.RS256),claims.build());
                token.sign(new RSASSASigner(FIXTURE_KEY));String bearer=token.serialize();
                admissions.add(bearer+"\n"+request.getMethod()+"\n"+request.getRequestURI());
                request.addHeader("Authorization","Bearer "+bearer);return request;
            } catch(Exception failure) { throw new IllegalStateException("Cannot sign synthetic fixture",failure); }
        };
    }
    @Test void headerOnlyHumanRecipeAdmissionIsDenied() throws Exception {
        mockMvc.perform(get("/api/v1/recipes/products/"+UUID.randomUUID())
                .header("X-Tenant-Id",UUID.randomUUID().toString()).header("X-User-Role","OWNER"))
                .andExpect(status().isUnauthorized());
    }






    @Autowired
    private WebApplicationContext context;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private RecipeService recipeService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        configureAuthority();
        if (objectMapper == null) {
            objectMapper = new ObjectMapper().findAndRegisterModules();
        }
        mockMvc = MockMvcBuilders
                .webAppContextSetup(context)
                .apply(SecurityMockMvcConfigurers.springSecurity())
                .build();
    }

    @Test
    @DisplayName("Chặn HTTP 401 Unauthorized khi truy cập API bảo vệ mà không có JWT token")
    void shouldReturn401WhenNoAuthentication() throws Exception {
        UUID productId = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/recipes/products/" + productId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("Full authentication is required to access this resource"));
    }

    @Test
    @DisplayName("Chặn HTTP 403 Forbidden khi vai trò CASHIER cố tình tạo hoặc sửa công thức")
    void shouldReturn403WhenCashierAttemptsToSaveRecipe() throws Exception {
        UUID productId = UUID.randomUUID();
        SaveRecipeRequest request = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(UUID.randomUUID(), new BigDecimal("50.0"), "g", null)
        ));

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(signed(UUID.fromString("11111111-1111-1111-1111-111111111111"),"CASHIER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.message").value("Access denied: You do not have permission to perform this action"));
    }

    @Test
    @DisplayName("Cho phép HTTP 200 OK khi vai trò OWNER lưu công thức định lượng")
    void shouldAllowOwnerToSaveRecipe() throws Exception {
        UUID productId = UUID.randomUUID();
        SaveRecipeRequest request = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(UUID.randomUUID(), new BigDecimal("50.0"), "g", null)
        ));

        RecipeDetailDto mockDto = new RecipeDetailDto(
                productId, "TS01", "Trà sữa", "ly",
                Instant.now(), Collections.emptyList()
        );
        when(recipeService.saveOrUpdateRecipe(any())).thenReturn(mockDto);

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(signed(UUID.fromString("11111111-1111-1111-1111-111111111111"),"OWNER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("Thiết lập công thức định lượng thành công"));
    }

    @Test
    @DisplayName("Cho phép HTTP 200 OK khi vai trò STOREKEEPER lưu công thức định lượng")
    void shouldAllowStorekeeperToSaveRecipe() throws Exception {
        UUID productId = UUID.randomUUID();
        SaveRecipeRequest request = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(UUID.randomUUID(), new BigDecimal("50.0"), "g", null)
        ));

        RecipeDetailDto mockDto = new RecipeDetailDto(
                productId, "TS01", "Trà sữa", "ly",
                Instant.now(), Collections.emptyList()
        );
        when(recipeService.saveOrUpdateRecipe(any())).thenReturn(mockDto);

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(signed(UUID.fromString("11111111-1111-1111-1111-111111111111"),"STOREKEEPER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    @DisplayName("Chặn HTTP 403 Forbidden khi vai trò STOREKEEPER cố tình xóa toàn bộ công thức món")
    void shouldDenyStorekeeperToDeleteEntireRecipe() throws Exception {
        UUID productId = UUID.randomUUID();

        mockMvc.perform(delete("/api/v1/recipes/products/" + productId)
                        .with(signed(UUID.fromString("11111111-1111-1111-1111-111111111111"),"STOREKEEPER")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName("Cho phép HTTP 200 OK khi vai trò OWNER xóa toàn bộ công thức món")
    void shouldAllowOwnerToDeleteEntireRecipe() throws Exception {
        UUID productId = UUID.randomUUID();
        doNothing().when(recipeService).deleteRecipeBySellingProductId(productId);

        mockMvc.perform(delete("/api/v1/recipes/products/" + productId)
                        .with(signed(UUID.fromString("11111111-1111-1111-1111-111111111111"),"OWNER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    @DisplayName("Cho phép HTTP 200 OK khi vai trò KITCHEN xem chi tiết công thức món")
    void shouldAllowKitchenToViewRecipeDetail() throws Exception {
        UUID productId = UUID.randomUUID();
        RecipeDetailDto mockDto = new RecipeDetailDto(
                productId, "TS01", "Trà sữa", "ly",
                Instant.now(), Collections.emptyList()
        );
        when(recipeService.getRecipeBySellingProductId(productId)).thenReturn(Optional.of(mockDto));

        mockMvc.perform(get("/api/v1/recipes/products/" + productId)
                        .with(signed(UUID.fromString("11111111-1111-1111-1111-111111111111"),"KITCHEN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.productName").value("Trà sữa"));
    }

    @Test
    @DisplayName("Cho phép truy cập công khai không cần token vào OpenAPI Docs")
    void shouldAllowPublicAccessToSwaggerDocs() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk());
    }
    @Test void directBearerBindsSignedScopesAndClearsThemAfterTheRequest() throws Exception {
        UUID tenant=UUID.randomUUID(),product=UUID.randomUUID();
        when(recipeService.getRecipeBySellingProductId(product)).thenAnswer(call -> {
            assertThat(TenantContextHolder.getTenantId()).isEqualTo(tenant);
            assertThat(TenantContextHolder.getBranchId()).isEqualTo(UUID.fromString("22222222-2222-2222-2222-222222222222"));
            return Optional.empty();
        });
        mockMvc.perform(get("/api/v1/recipes/products/"+product).with(signed(tenant,"OWNER")))
                .andExpect(status().isNotFound());
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(TenantContextHolder.getBranchId()).isNull();
    }
    @Test void candidateHeadersCannotReplaceSignedTenantOrBranch() throws Exception {
        UUID tenant=UUID.randomUUID();String path="/api/v1/recipes/products/"+UUID.randomUUID();
        mockMvc.perform(get(path).with(signed(tenant,"OWNER")).header("X-Tenant-Id",UUID.randomUUID().toString()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(path).with(signed(tenant,"OWNER")).header("X-Branch-Id",UUID.randomUUID().toString()))
                .andExpect(status().isUnauthorized());
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(TenantContextHolder.getBranchId()).isNull();
    }

    @Test void decoderDependencyFailureIs503WithoutBusinessOrAuthorityFallback() throws Exception {
        doThrow(new JwtException("Synthetic JWKS dependency unavailable")).when(fixtureDecoder).decode(anyString());
        mockMvc.perform(get("/api/v1/recipes/products/"+UUID.randomUUID()).with(signed(UUID.randomUUID(),"OWNER")))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value(503));
        verifyNoInteractions(accessAuthority,recipeService);
    }
    @Test void malformedCredentialStillUses401() throws Exception {
        mockMvc.perform(get("/api/v1/recipes/products/"+UUID.randomUUID()).header("Authorization","Bearer not-a-jwt"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(accessAuthority,recipeService);
    }

    @Test void expiredVerifiedBudgetCannotReachBusinessDispatch() throws Exception {
        doAnswer(call->System.nanoTime()-1).when(accessAuthority).verifyUntil(anyString(),anyString(),anyString());
        mockMvc.perform(get("/api/v1/recipes/products/"+UUID.randomUUID()).with(signed(UUID.randomUUID(),"OWNER")))
                .andExpect(status().isServiceUnavailable());
        verifyNoInteractions(recipeService);
    }

}
