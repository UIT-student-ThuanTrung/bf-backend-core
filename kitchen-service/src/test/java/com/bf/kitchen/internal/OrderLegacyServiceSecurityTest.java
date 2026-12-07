package com.bf.kitchen.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bf.common.config.CommonAutoConfiguration;
import com.bf.common.multitenancy.TenantContextFilter;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.config.SecurityConfig;
import com.bf.kitchen.entity.KitchenInbox;
import com.bf.kitchen.exception.GlobalExceptionHandler;
import com.bf.kitchen.internal.controller.InternalKitchenReceiverController;
import com.bf.kitchen.repository.KitchenInboxRepository;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.service.KitchenTicketReceiveService;
import com.bf.kitchen.service.impl.KitchenTicketUpdateServiceImpl;
import com.bf.kitchen.websocket.KitchenEventPublisher;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Actual legacy security chain and receiver, mocked repositories/sinks; not HTTP/PostgreSQL
 * durability proof.
 */
class OrderLegacyServiceSecurityTest {
    private static final String GATEWAY = "qa-kitchen-gateway-only";
    private static final String ORDER = "qa-order-kitchen-only";
    private static final UUID TENANT = UUID.randomUUID(),
            BRANCH = UUID.randomUUID(),
            EVENT = UUID.randomUUID(),
            ORDER_ID = UUID.randomUUID(),
            ITEM = UUID.randomUUID(),
            TABLE = UUID.randomUUID();
    private static final List<String> ACTIONS = List.of("cancel-item", "modify-item", "move-table");

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        TenantContextHolder.clear();
    }

    private WebApplicationContextRunner receiver(String configured) {
        var runner =
                new WebApplicationContextRunner()
                        .withConfiguration(
                                AutoConfigurations.of(PropertyPlaceholderAutoConfiguration.class))
                        .withUserConfiguration(
                                Receiver.class,
                                CommonAutoConfiguration.SecurityInfrastructureConfiguration.class)
                        .withPropertyValues("security.internal.secret-key=" + GATEWAY);
        if (configured != null) {
            runner = runner.withPropertyValues("kitchen.order-secret=" + configured);
        }
        return runner;
    }

    private MockMvc mvc(WebApplicationContext context) {
        return MockMvcBuilders.webAppContextSetup(context)
                .addFilters(new TenantContextFilter())
                .apply(springSecurity())
                .build();
    }

    private MockHttpServletRequestBuilder request(String action, String credential) {
        String body =
                "{\"eventId\":\""
                        + EVENT
                        + "\",\"orderId\":\""
                        + ORDER_ID
                        + "\","
                        + ("move-table".equals(action)
                                ? "\"newTableId\":\"" + TABLE + "\""
                                : "\"orderItemId\":\"" + ITEM + "\"")
                        + "}";
        var request =
                post("/internal/kitchen/" + action)
                        .header("X-Tenant-Id", TENANT)
                        .header("X-Branch-Id", BRANCH)
                        .contentType("application/json")
                        .content(body);
        if (credential != null) {
            request.header("X-Internal-Secret", credential);
        }
        return request;
    }

    private void noEffects(WebApplicationContext context) {
        verifyNoInteractions(
                context.getBean(KitchenInboxRepository.class),
                context.getBean(KitchenTicketRepository.class),
                context.getBean(PrepAreaRepository.class),
                context.getBean(KitchenEventPublisher.class));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t", GATEWAY})
    void absentBlankOrGatewayReusedConfigurationFailsBeforeRepositories(String configured) {
        receiver(configured)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed();
                            var mvc = mvc(context.getSourceApplicationContext());
                            for (String action : ACTIONS) {
                                mvc.perform(request(action, ORDER))
                                        .andExpect(status().isUnauthorized());
                                mvc.perform(request(action, null))
                                        .andExpect(status().isUnauthorized());
                            }
                            noEffects(context.getSourceApplicationContext());
                        });
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "wrong-qa-credential", GATEWAY})
    void invalidPresentedCredentialIsDeniedBeforeRepositories(String supplied) {
        receiver(ORDER)
                .run(
                        context -> {
                            var mvc = mvc(context.getSourceApplicationContext());
                            for (String action : ACTIONS) {
                                mvc.perform(request(action, supplied))
                                        .andExpect(status().isUnauthorized());
                            }
                            noEffects(context.getSourceApplicationContext());
                        });
    }

    @Test
    void dedicatedCredentialRetainsScopedQueriesAndAckForAllLegacyUpdates() {
        receiver(ORDER)
                .run(
                        context -> {
                            var inbox = context.getBean(KitchenInboxRepository.class);
                            var tickets = context.getBean(KitchenTicketRepository.class);
                            when(inbox.findByEventId(EVENT)).thenReturn(Optional.empty());
                            when(tickets.findByTenantIdAndBranchIdAndOrderId(
                                            TENANT, BRANCH, ORDER_ID))
                                    .thenReturn(List.of());
                            var mvc = mvc(context.getSourceApplicationContext());
                            for (String action : ACTIONS) {
                                mvc.perform(request(action, ORDER))
                                        .andExpect(status().isOk())
                                        .andExpect(
                                                jsonPath("$.data.eventId").value(EVENT.toString()))
                                        .andExpect(jsonPath("$.data.durable").value(true));
                            }
                            verify(tickets, times(3))
                                    .findByTenantIdAndBranchIdAndOrderId(TENANT, BRANCH, ORDER_ID);
                            verify(inbox, times(3)).save(any());
                            verify(tickets, never()).save(any());
                            verifyNoInteractions(context.getBean(KitchenEventPublisher.class));
                            assertThat(TenantContextHolder.getTenantId()).isNull();
                            assertThat(TenantContextHolder.getBranchId()).isNull();
                            assertThat(SecurityContextHolder.getContext().getAuthentication())
                                    .isNull();
                        });
    }

    @Test
    void existingReplayAckRemainsBehindCredentialValidation() {
        receiver(ORDER)
                .run(
                        context -> {
                            var inbox = context.getBean(KitchenInboxRepository.class);
                            when(inbox.findByEventId(EVENT))
                                    .thenReturn(
                                            Optional.of(
                                                    KitchenInbox.builder().eventId(EVENT).build()));
                            var mvc = mvc(context.getSourceApplicationContext());
                            mvc.perform(request("cancel-item", "wrong-qa-credential"))
                                    .andExpect(status().isUnauthorized());
                            verifyNoInteractions(inbox);
                            mvc.perform(request("cancel-item", ORDER))
                                    .andExpect(status().isOk())
                                    .andExpect(jsonPath("$.data.durable").value(true));
                            verify(inbox).findByEventId(EVENT);
                            verify(inbox, never()).save(any());
                            verifyNoInteractions(context.getBean(KitchenTicketRepository.class));
                        });
    }

    @Test
    void missingMalformedScopeMixedActorsAndDuplicateCredentialsAreDenied() {
        receiver(ORDER)
                .run(
                        context -> {
                            var mvc = mvc(context.getSourceApplicationContext());
                            for (String action : ACTIONS) {
                                for (String header : List.of("X-Tenant-Id", "X-Branch-Id")) {
                                    mvc.perform(
                                                    request(action, ORDER)
                                                            .with(
                                                                    r -> {
                                                                        r.removeHeader(header);
                                                                        return r;
                                                                    }))
                                            .andExpect(status().isUnauthorized());
                                }
                                mvc.perform(
                                                request(action, ORDER)
                                                        .header("X-User-Id", UUID.randomUUID())
                                                        .header("X-User-Role", "OWNER"))
                                        .andExpect(status().isUnauthorized());
                                mvc.perform(
                                                request(action, ORDER)
                                                        .header("X-Internal-Secret", ORDER))
                                        .andExpect(status().isUnauthorized());
                            }
                            mvc.perform(
                                            request("cancel-item", ORDER)
                                                    .with(
                                                            r -> {
                                                                r.removeHeader("X-Tenant-Id");
                                                                r.addHeader(
                                                                        "X-Tenant-Id", "malformed");
                                                                return r;
                                                            }))
                                    .andExpect(status().isBadRequest());
                            mvc.perform(
                                            get("/api/v1/kitchen/tickets")
                                                    .header("X-Internal-Secret", ORDER))
                                    .andExpect(status().isUnauthorized());
                            noEffects(context.getSourceApplicationContext());
                            assertThat(TenantContextHolder.getTenantId()).isNull();
                        });
    }

    @Test
    void productionConfigurationRequiresExplicitGatewayCredentialAtStartup() {
        new WebApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(PropertyPlaceholderAutoConfiguration.class))
                .withUserConfiguration(
                        Receiver.class,
                        CommonAutoConfiguration.SecurityInfrastructureConfiguration.class)
                .withInitializer(
                        context -> {
                            var properties = context.getEnvironment().getPropertySources();
                            properties.remove(
                                    StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                            properties.remove(
                                    StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
                            try {
                                new YamlPropertySourceLoader()
                                        .load(
                                                "production-defaults",
                                                new ClassPathResource("application.yml"))
                                        .forEach(properties::addLast);
                            } catch (IOException failure) {
                                throw new UncheckedIOException(failure);
                            }
                        })
                .run(
                        context -> {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure())
                                    .hasStackTraceContaining("INTERNAL_GATEWAY_SECRET");
                        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import({
        SecurityConfig.class,
        InternalKitchenReceiverController.class,
        KitchenTicketUpdateServiceImpl.class,
        GlobalExceptionHandler.class
    })
    static class Receiver {
        @Bean
        KitchenTicketReceiveService receiveService() {
            return mock(KitchenTicketReceiveService.class);
        }

        @Bean
        KitchenInboxRepository inbox() {
            return mock(KitchenInboxRepository.class);
        }

        @Bean
        KitchenTicketRepository tickets() {
            return mock(KitchenTicketRepository.class);
        }

        @Bean
        PrepAreaRepository prepAreas() {
            return mock(PrepAreaRepository.class);
        }

        @Bean
        KitchenEventPublisher publisher() {
            return mock(KitchenEventPublisher.class);
        }
    }
}
