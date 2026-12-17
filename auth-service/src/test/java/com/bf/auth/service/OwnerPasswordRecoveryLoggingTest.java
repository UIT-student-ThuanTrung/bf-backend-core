package com.bf.auth.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.bf.auth.controller.OwnerAuthController;
import com.bf.auth.dto.request.ForgotPasswordRequest;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.impl.LogEmailServiceImpl;
import com.bf.auth.service.impl.OwnerAuthServiceImpl;
import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Real controller/service/adapter calls; infrastructure doubles, no HTTP security-chain or database claim. */
class OwnerPasswordRecoveryLoggingTest {

    private static final String EMAIL = "owner@example.invalid";
    private static final String TOKEN = "synthetic-flow-secret-6c1f2928";
    private static final String GENERIC_RESPONSE =
            "If your email is registered in our system, you will receive a password reset link shortly.";

    private final UserRepository users = mock(UserRepository.class);
    private final PasswordResetTokenService tokens = mock(PasswordResetTokenService.class);
    private final TokenRevocationService revocation = mock(TokenRevocationService.class);
    private final OwnerAuthServiceImpl service = new OwnerAuthServiceImpl(
            org.mockito.Mockito.mock(AuthSqlScope.class), users, mock(TenantRepository.class),
            mock(PasswordEncoder.class), mock(JwtTokenService.class), mock(LoginAttemptService.class),
            tokens, new LogEmailServiceImpl(), revocation, mock(OwnerMfaService.class));
    private final OwnerAuthController controller = new OwnerAuthController(service);
    private final ListAppender<ILoggingEvent> captured = new ListAppender<>();
    private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    private final Logger adapterLogger = (Logger) LoggerFactory.getLogger(LogEmailServiceImpl.class);
    private final Logger serviceLogger = (Logger) LoggerFactory.getLogger(OwnerAuthServiceImpl.class);
    private Level previousRootLevel;
    private Level previousAdapterLevel;
    private Level previousServiceLevel;
    private boolean previousAdapterAdditivity;
    private boolean previousServiceAdditivity;

    @BeforeEach
    void captureFlowLogs() {
        previousRootLevel = root.getLevel();
        previousAdapterLevel = adapterLogger.getLevel();
        previousServiceLevel = serviceLogger.getLevel();
        previousAdapterAdditivity = adapterLogger.isAdditive();
        previousServiceAdditivity = serviceLogger.isAdditive();
        root.setLevel(Level.TRACE);
        adapterLogger.setLevel(Level.TRACE);
        serviceLogger.setLevel(Level.TRACE);
        adapterLogger.setAdditive(true);
        serviceLogger.setAdditive(true);
        captured.start();
        root.addAppender(captured);
    }

    @AfterEach
    void restoreFlowContext() {
        root.detachAppender(captured);
        captured.stop();
        root.setLevel(previousRootLevel);
        adapterLogger.setLevel(previousAdapterLevel);
        serviceLogger.setLevel(previousServiceLevel);
        adapterLogger.setAdditive(previousAdapterAdditivity);
        serviceLogger.setAdditive(previousServiceAdditivity);
        TenantContextHolder.clear();
    }

    @Test
    void eligibleOwnerUsesRealSafeAdapterWithoutLeakingTokenInLogsOrResponse() {
        User owner = user("OWNER", UserStatus.ACTIVE);
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(owner));
        when(tokens.generateAndSaveToken(owner)).thenReturn(TOKEN);

        var response = controller.forgotPassword(new ForgotPasswordRequest("  OWNER@example.invalid  "));

        assertGenericResponse(response);
        verify(users).findByEmail(EMAIL);
        verify(tokens).generateAndSaveToken(owner);
        verifyNoMoreInteractions(tokens);
        verifyNoInteractions(revocation);
        long adapterEvents = captured.list.stream()
                .filter(event -> event.getLoggerName().equals(LogEmailServiceImpl.class.getName())).count();
        assertThat(adapterEvents).as("eligible request reaches actual adapter exactly once").isEqualTo(1);
        assertThat(captured.list.stream().anyMatch(event ->
                event.getFormattedMessage().contains("no email was sent"))).isTrue();
        assertNoCredentialInCapturedLogs();
    }

    @Test
    void unknownEmailKeepsGenericResponseWithoutTokenOrMockDelivery() {
        when(users.findByEmail(EMAIL)).thenReturn(Optional.empty());
        assertRejectedRecoveryHasNoSideEffects();
    }

    @ParameterizedTest
    @EnumSource(value = UserStatus.class, names = {"PENDING_STORE", "INACTIVE", "LOCKED"})
    void inactiveOwnerDoesNotGenerateOrSendToken(UserStatus status) {
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(user("OWNER", status)));
        assertRejectedRecoveryHasNoSideEffects();
    }

    @ParameterizedTest
    @ValueSource(strings = {"MANAGER", "WAITER"})
    void nonOwnerKeepsExistingEligibilityAndGenericResponse(String role) {
        when(users.findByEmail(EMAIL)).thenReturn(Optional.of(user(role, UserStatus.ACTIVE)));
        assertRejectedRecoveryHasNoSideEffects();
    }

    private void assertRejectedRecoveryHasNoSideEffects() {
        assertGenericResponse(controller.forgotPassword(new ForgotPasswordRequest(EMAIL)));
        verifyNoInteractions(tokens, revocation);
        assertThat(captured.list.stream().anyMatch(event ->
                event.getLoggerName().equals(LogEmailServiceImpl.class.getName())))
                .as("ineligible request never reaches email adapter").isFalse();
        assertNoCredentialInCapturedLogs();
    }

    private void assertGenericResponse(ResponseEntity<ApiResponse<Void>> response) {
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        ApiResponse<Void> body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.success()).isTrue();
        assertThat(body.code()).isEqualTo(200);
        assertThat(body.message()).isEqualTo(GENERIC_RESPONSE);
        assertThat(body.data()).isNull();
        assertThat(body.errors()).isNull();
        assertThat(body.toString().contains(TOKEN)).as("response never contains reset credential").isFalse();
    }

    private void assertNoCredentialInCapturedLogs() {
        for (ILoggingEvent event : captured.list) {
            String arguments = Arrays.deepToString(event.getArgumentArray());
            String throwable = event.getThrowableProxy() == null ? "" : event.getThrowableProxy().getMessage();
            for (String forbidden : new String[]{TOKEN, "6c1f2928", "?token="}) {
                boolean leaked = event.getFormattedMessage().contains(forbidden)
                        || event.getMessage().contains(forbidden) || arguments.contains(forbidden)
                        || (throwable != null && throwable.contains(forbidden));
                assertThat(leaked).as("flow log event must not contain reset credential").isFalse();
            }
        }
    }

    private User user(String role, UserStatus status) {
        return User.builder().id(UUID.randomUUID()).tenantId(UUID.randomUUID()).email(EMAIL)
                .fullName("Synthetic Owner").roleCode(role).status(status).build();
    }
}
