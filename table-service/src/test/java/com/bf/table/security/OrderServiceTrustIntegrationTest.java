package com.bf.table.security;

import com.bf.table.dto.response.DurableAck;
import com.bf.table.dto.response.TableAuthority;
import com.bf.common.config.CommonAutoConfiguration;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextFilter;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.config.SecurityConfig;
import com.bf.table.exception.GlobalExceptionHandler;
import com.bf.table.internal.controller.InternalTableSyncController;
import com.bf.table.service.TableService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Production security chain/controller and tenant filter; business service is mocked, no network/DB proof. */
class OrderServiceTrustIntegrationTest {
    private static final String GATEWAY = "qa-table-gateway-only";
    private static final String ORDER = "qa-order-table-only";
    private static final UUID TENANT = UUID.randomUUID(), BRANCH = UUID.randomUUID(), TABLE = UUID.randomUUID();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        TenantContextHolder.clear();
    }

    private WebApplicationContextRunner receiver(String gateway, String order) {
        var runner = new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PropertyPlaceholderAutoConfiguration.class))
                .withUserConfiguration(Receiver.class,
                CommonAutoConfiguration.SecurityInfrastructureConfiguration.class);
        if (gateway != null) {
            runner = runner.withPropertyValues("security.internal.secret-key=" + gateway);
        }
        if (order != null) {
            runner = runner.withPropertyValues("table.order-secret=" + order);
        }
        return runner;
    }

    private MockMvc mvc(WebApplicationContext context) {
        return MockMvcBuilders.webAppContextSetup(context).addFilters(new TenantContextFilter())
                .apply(springSecurity()).build();
    }

    private MockHttpServletRequestBuilder verifyRequest(String secret) {
        var request = post("/internal/v1/tables/verify-table")
                .header("X-Tenant-Id", TENANT).header("X-Branch-Id", BRANCH)
                .contentType("application/json").content("{\"tableId\":\"" + TABLE + "\"}");
        if (secret != null) {
            request.header("X-Internal-Secret", secret);
        }
        return request;
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t"})
    void absentOrBlankOrderConfigurationFailsBeforeBusiness(String configured) {
        receiver(GATEWAY, configured).run(context -> {
            assertThat(context).hasNotFailed();
            var mvc = mvc(context.getSourceApplicationContext());
            for (String presented : new String[] {null, ORDER, GATEWAY}) {
                mvc.perform(verifyRequest(presented)).andExpect(status().isUnauthorized());
            }
            verifyNoInteractions(context.getBean(TableService.class));
        });
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "wrong-qa-credential", GATEWAY})
    void invalidOrGatewayCredentialCannotInvokeOrderReceiver(String presented) {
        receiver(GATEWAY, ORDER).run(context -> {
            mvc(context.getSourceApplicationContext()).perform(verifyRequest(presented)).andExpect(status().isUnauthorized());
            verifyNoInteractions(context.getBean(TableService.class));
        });
    }

    @Test
    void validOrderCredentialVerifiesScopedResourceAndPreservesDurableAck() {
        receiver(GATEWAY, ORDER).run(context -> {
            var service = context.getBean(TableService.class);
            var event = UUID.randomUUID();
            when(service.verifyTable(TABLE, TENANT, BRANCH)).thenReturn(
                    new TableAuthority(TABLE, TENANT, BRANCH, true, "AVAILABLE"));
            when(service.receiveTableEvent(any(), any(), any())).thenReturn(new DurableAck(event, true));
            var mvc = mvc(context.getSourceApplicationContext());
            mvc.perform(verifyRequest(ORDER)).andExpect(status().isOk()).andExpect(jsonPath("$.data.tableId").value(TABLE.toString()));
            mvc.perform(post("/internal/v1/tables/receive").header("X-Internal-Secret", ORDER)
                    .header("X-Tenant-Id", TENANT).header("X-Branch-Id", BRANCH)
                    .contentType("application/json").content("{\"eventId\":\"" + event + "\",\"tableId\":\"" + TABLE
                            + "\",\"orderId\":\"" + UUID.randomUUID() + "\",\"claimEpoch\":1,\"orderVersion\":1,"
                            + "\"status\":\"OCCUPIED\",\"occurredAt\":\"2026-11-29T00:00:00Z\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.eventId").value(event.toString()))
                    .andExpect(jsonPath("$.data.durable").value(true));
            verify(service).verifyTable(TABLE, TENANT, BRANCH);
            assertThat(TenantContextHolder.getTenantId()).isNull();
            assertThat(TenantContextHolder.getBranchId()).isNull();
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        });
    }

    @Test
    void credentialCollisionAndMixedActorAuthenticationAreDenied() {
        receiver(GATEWAY, GATEWAY).run(context -> {
            mvc(context.getSourceApplicationContext()).perform(verifyRequest(GATEWAY)).andExpect(status().isUnauthorized());
            verifyNoInteractions(context.getBean(TableService.class));
        });
        receiver(GATEWAY, ORDER).run(context -> {
            var mvc = mvc(context.getSourceApplicationContext());
            mvc.perform(verifyRequest(ORDER).header("X-User-Id", UUID.randomUUID()).header("X-User-Role", "OWNER"))
                    .andExpect(status().isUnauthorized());
            mvc.perform(verifyRequest(GATEWAY).header("X-User-Id", UUID.randomUUID()).header("X-User-Role", "OWNER"))
                    .andExpect(status().isUnauthorized());
            mvc.perform(verifyRequest(ORDER).header("X-Internal-Secret", ORDER)).andExpect(status().isUnauthorized());
            verifyNoInteractions(context.getBean(TableService.class));
        });
    }

    @Test
    void missingMalformedScopeAndForeignResourceDoNotBecomeAuthority() {
        receiver(GATEWAY, ORDER).run(context -> {
            var mvc = mvc(context.getSourceApplicationContext());
            for (String header : new String[] {"X-Tenant-Id", "X-Branch-Id"}) {
                mvc.perform(verifyRequest(ORDER).with(request -> {
                    request.removeHeader(header);
                    return request;
                }))
                        .andExpect(status().isUnauthorized());
            }
            mvc.perform(verifyRequest(ORDER).with(request -> {
                request.removeHeader("X-Tenant-Id");
                request.addHeader("X-Tenant-Id", "malformed");
                return request;
            })).andExpect(status().isBadRequest());
            var service = context.getBean(TableService.class);
            verifyNoInteractions(service);
            when(service.verifyTable(TABLE, TENANT, BRANCH)).thenThrow(new ResourceNotFoundException("Table not found"));
            mvc.perform(verifyRequest(ORDER)).andExpect(status().isNotFound());
            assertThat(TenantContextHolder.getTenantId()).isNull();
        });
    }

    @Test
    void missingGatewayConfigurationDoesNotAuthenticateForgedDelegation() {
        receiver(null, ORDER).run(context -> {
            assertThat(context).hasNotFailed();
            mvc(context.getSourceApplicationContext()).perform(verifyRequest(null)
                    .header("X-User-Id", UUID.randomUUID()).header("X-User-Role", "OWNER"))
                    .andExpect(status().isUnauthorized());
            verifyNoInteractions(context.getBean(TableService.class));
        });
    }

    @Test
    void legacySyncRemainsCredentialCheckedAndDoesNotGainOrderServiceAuthority() {
        receiver(GATEWAY, ORDER).run(context -> {
            var mvc = mvc(context.getSourceApplicationContext());
            mvc.perform(put("/internal/v1/tables/" + TABLE + "/sync-status")
                    .header("X-Internal-Secret", ORDER).header("X-Tenant-Id", TENANT).header("X-Branch-Id", BRANCH)
                    .contentType("application/json").content("{\"status\":\"AVAILABLE\"}"))
                    .andExpect(status().isUnauthorized());
            verifyNoInteractions(context.getBean(TableService.class));
            mvc.perform(put("/internal/v1/tables/" + TABLE + "/sync-status")
                    .header("X-Internal-Secret", GATEWAY).header("X-Tenant-Id", TENANT).header("X-Branch-Id", BRANCH)
                    .header("X-User-Id", UUID.randomUUID()).header("X-User-Role", "OWNER")
                    .contentType("application/json").content("{\"status\":\"AVAILABLE\"}"))
                    .andExpect(status().isOk());
            verify(context.getBean(TableService.class)).syncTableFromOrder(any(), any(), any());
        });
        receiver(null, ORDER).run(context -> {
            mvc(context.getSourceApplicationContext()).perform(put("/internal/v1/tables/" + TABLE + "/sync-status")
                    .header("X-Tenant-Id", TENANT).header("X-Branch-Id", BRANCH)
                    .contentType("application/json").content("{\"status\":\"AVAILABLE\"}"))
                    .andExpect(status().isUnauthorized());
            verifyNoInteractions(context.getBean(TableService.class));
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import({SecurityConfig.class, InternalTableSyncController.class, GlobalExceptionHandler.class})
    static class Receiver {
        @Bean
        TableService tableService() {
            return mock(TableService.class);
        }
    }
}
