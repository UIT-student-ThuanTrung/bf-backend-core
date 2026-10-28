package com.bf.table.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class WebSocketAuthChannelInterceptorTest {

    private final WebSocketAuthChannelInterceptor interceptor = new WebSocketAuthChannelInterceptor();
    private final MessageChannel channel = mock(MessageChannel.class);

    @Test
    @DisplayName("STOMP CONNECT: Trích xuất và lưu tenantId, branchId, userId vào session attributes")
    void shouldExtractHeadersOnConnect() {
        UUID tenantId = UUID.randomUUID();
        UUID branchId = UUID.randomUUID();

        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.addNativeHeader("X-Tenant-Id", tenantId.toString());
        accessor.addNativeHeader("X-Branch-Id", branchId.toString());
        accessor.addNativeHeader("X-User-Id", "cashier-01");
        accessor.setSessionAttributes(new HashMap<>());

        Message<?> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        Message<?> result = interceptor.preSend(message, channel);

        assertThat(result).isNotNull();
        StompHeaderAccessor resultAccessor = StompHeaderAccessor.wrap(result);
        Map<String, Object> sessionAttributes = resultAccessor.getSessionAttributes();
        assertThat(sessionAttributes).isNotNull();
        assertThat(sessionAttributes.get(WebSocketAuthChannelInterceptor.SESSION_TENANT_ID)).isEqualTo(tenantId);
        assertThat(sessionAttributes.get(WebSocketAuthChannelInterceptor.SESSION_BRANCH_ID)).isEqualTo(branchId);
        assertThat(sessionAttributes.get(WebSocketAuthChannelInterceptor.SESSION_USER_ID)).isEqualTo("cashier-01");
    }

    @Test
    @DisplayName("AC-06: SUBSCRIBE hợp lệ khi destination trùng khớp chính xác tenantId và branchId trong session")
    void shouldAllowSubscription_WhenTenantAndBranchMatch() {
        UUID tenantId = UUID.randomUUID();
        UUID branchId = UUID.randomUUID();

        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination("/topic/tenants/" + tenantId + "/branches/" + branchId + "/tables");

        Map<String, Object> sessionAttributes = new HashMap<>();
        sessionAttributes.put(WebSocketAuthChannelInterceptor.SESSION_TENANT_ID, tenantId);
        sessionAttributes.put(WebSocketAuthChannelInterceptor.SESSION_BRANCH_ID, branchId);
        accessor.setSessionAttributes(sessionAttributes);

        Message<?> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        Message<?> result = interceptor.preSend(message, channel);
        assertThat(result).isNotNull();
    }

    @Test
    @DisplayName("AC-06: Chặn đứng SUBSCRIBE khi cố tình nghe lén Tenant khác (Cross-tenant leak prevention)")
    void shouldBlockSubscription_WhenTenantDoesNotMatch() {
        UUID myTenantId = UUID.randomUUID();
        UUID otherTenantId = UUID.randomUUID();
        UUID branchId = UUID.randomUUID();

        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination("/topic/tenants/" + otherTenantId + "/branches/" + branchId + "/tables");

        Map<String, Object> sessionAttributes = new HashMap<>();
        sessionAttributes.put(WebSocketAuthChannelInterceptor.SESSION_TENANT_ID, myTenantId);
        sessionAttributes.put(WebSocketAuthChannelInterceptor.SESSION_BRANCH_ID, branchId);
        accessor.setSessionAttributes(sessionAttributes);

        Message<?> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("AC-06");
    }

    @Test
    @DisplayName("AC-06: Chặn đứng SUBSCRIBE khi cố tình nghe lén Chi nhánh khác trong cùng quán")
    void shouldBlockSubscription_WhenBranchDoesNotMatch() {
        UUID tenantId = UUID.randomUUID();
        UUID myBranchId = UUID.randomUUID();
        UUID otherBranchId = UUID.randomUUID();

        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination("/topic/tenants/" + tenantId + "/branches/" + otherBranchId + "/tables");

        Map<String, Object> sessionAttributes = new HashMap<>();
        sessionAttributes.put(WebSocketAuthChannelInterceptor.SESSION_TENANT_ID, tenantId);
        sessionAttributes.put(WebSocketAuthChannelInterceptor.SESSION_BRANCH_ID, myBranchId);
        accessor.setSessionAttributes(sessionAttributes);

        Message<?> message = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());

        assertThatThrownBy(() -> interceptor.preSend(message, channel))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("AC-06");
    }
}
