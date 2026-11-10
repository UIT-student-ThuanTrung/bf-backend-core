package com.bf.recipe.versioned;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.recipe.client.config.TenantHeaderInterceptor;
import com.bf.recipe.exception.ServiceUnavailableException;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class RecipeOwnerClientTest {
    MockRestServiceServer server;
    RecipeOwnerClient client;
    UUID tenant=UUID.randomUUID(), id=UUID.randomUUID(), user=UUID.randomUUID();
    @BeforeEach void setup() {
        TenantContextHolder.setTenantId(tenant);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user.toString(),null,List.of()));
        var builder=RestClient.builder().requestInterceptor(new TenantHeaderInterceptor("test-internal-only"));
        server=MockRestServiceServer.bindTo(builder).build();
        client=new RecipeOwnerClient(builder,"http://catalog");
    }
    @AfterEach void clear() { SecurityContextHolder.clearContext(); TenantContextHolder.clear(); }
    @Test void readsEnvelopeAndPropagatesTenantAndAuthenticatedIdentity() {
        server.expect(requestTo("http://catalog/api/v1/products/recipe-owners/PRODUCT_VARIANT/"+id))
                .andExpect(header("X-Tenant-Id",tenant.toString())).andExpect(header("X-User-Id",user.toString()))
                .andExpect(header("X-Internal-Secret","test-internal-only"))
                .andRespond(withSuccess("{\"success\":true,\"code\":200,\"data\":{\"ownerType\":\"PRODUCT_VARIANT\",\"ownerId\":\""+
                        id+"\",\"active\":true,\"allowedOptionItemIds\":[],\"optionGroups\":[]}}",MediaType.APPLICATION_JSON));
        assertThat(client.get(RecipeOwnerType.PRODUCT_VARIANT,id).ownerId()).isEqualTo(id);
        server.verify();
    }
    @Test void foreignOrMissingOwnerDoesNotBecomeAnEmptyRecipe() {
        server.expect(anything()).andRespond(withResourceNotFound());
        assertThatThrownBy(() -> client.get(RecipeOwnerType.PRODUCT_VARIANT,id))
                .isInstanceOf(com.bf.common.exception.ResourceNotFoundException.class);
        server.verify();
    }
    @Test void refusesInvalidEnvelope() {
        server.expect(anything()).andRespond(withSuccess("{\"success\":true,\"data\":null}",MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.get(RecipeOwnerType.PRODUCT_VARIANT,id)).isInstanceOf(ServiceUnavailableException.class);
        server.verify();
    }
    @Test void dependencyFailureIsReportedAsUnavailable() {
        server.expect(anything()).andRespond(withServerError());
        assertThatThrownBy(() -> client.get(RecipeOwnerType.PRODUCT_VARIANT,id)).isInstanceOf(ServiceUnavailableException.class);
        server.verify();
    }
    @Test void missingGroupMetadataRequiresCatalogUpgrade() {
        server.expect(anything()).andRespond(withSuccess("{\"success\":true,\"data\":{\"ownerType\":\"PRODUCT_VARIANT\",\"ownerId\":\""+
                id+"\",\"active\":true,\"allowedOptionItemIds\":[]}}",MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.get(RecipeOwnerType.PRODUCT_VARIANT,id)).isInstanceOf(ServiceUnavailableException.class);
        server.verify();
    }
}
