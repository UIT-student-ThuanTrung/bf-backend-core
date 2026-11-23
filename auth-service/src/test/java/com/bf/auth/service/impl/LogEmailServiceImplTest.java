package com.bf.auth.service.impl;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Instant;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class LogEmailServiceImplTest {

    private static final String TOKEN = "synthetic-reset-secret-83a741c9";
    private static final String RECIPIENT = "synthetic-owner@example.invalid";
    private static final String NAME = "Synthetic Recipient";
    private static final String BASE_URL = "https://example.invalid/reset-password";

    private final LogEmailServiceImpl adapter = new LogEmailServiceImpl();
    private final ListAppender<ILoggingEvent> captured = new ListAppender<>();
    private Logger logger;
    private Level previousLevel;
    private boolean previousAdditivity;

    @BeforeEach
    void captureOnlyInMemory() {
        logger = (Logger) LoggerFactory.getLogger(LogEmailServiceImpl.class);
        previousLevel = logger.getLevel();
        previousAdditivity = logger.isAdditive();
        logger.setLevel(Level.TRACE);
        logger.setAdditive(false);
        captured.start();
        logger.addAppender(captured);
    }

    @AfterEach
    void restoreLogger() {
        logger.detachAppender(captured);
        captured.stop();
        logger.setLevel(previousLevel);
        logger.setAdditive(previousAdditivity);
    }

    @Test
    void neverLogsResetCredentials() {
        adapter.sendPasswordResetEmail(RECIPIENT, NAME, TOKEN, Instant.parse("2030-01-01T00:00:00Z"));

        assertThat(captured.list.isEmpty()).as("adapter emits an observable diagnostic").isFalse();
        assertNotCaptured(TOKEN, "83a741c9", BASE_URL, "?token=", RECIPIENT, NAME);
        assertSafeDiagnostics(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"INFO", "DEBUG", "TRACE"})
    void diagnosticLevelsNeverEnableCredentialLogging(String level) {
        logger.setLevel(Level.toLevel(level));
        adapter.sendPasswordResetEmail(RECIPIENT, NAME, TOKEN, Instant.now());
        assertNotCaptured(TOKEN, RECIPIENT, NAME, PasswordResetTokenServiceImpl.hashToken(TOKEN));
        assertSafeDiagnostics(1);
    }

    @Test
    void distinctInvocationsDoNotRetainOrLogEitherCredential() {
        String secondToken = "synthetic-second-secret-c4b821e6";
        adapter.sendPasswordResetEmail(RECIPIENT, NAME, TOKEN, Instant.now());
        adapter.sendPasswordResetEmail(RECIPIENT, NAME, secondToken, Instant.now());
        assertNotCaptured(TOKEN, secondToken, "83a741c9", "c4b821e6", RECIPIENT, NAME);
        assertSafeDiagnostics(2);
    }

    @Test
    void recipientInputCannotInjectCredentialsOrAdditionalLogLines() {
        String injectedRecipient = RECIPIENT + "\r\nAuthorization: Bearer " + TOKEN;
        String injectedName = NAME + "\n" + BASE_URL + "?token=" + TOKEN;
        adapter.sendPasswordResetEmail(injectedRecipient, injectedName, TOKEN, Instant.now());
        assertNotCaptured(TOKEN, "Authorization", RECIPIENT, NAME, BASE_URL, "?token=", "\r", "\n");
        assertSafeDiagnostics(1);
    }

    @Test
    void nullOrBlankInputsDoNotAddValidationOrEchoInput() {
        adapter.sendPasswordResetEmail(null, null, null, null);
        adapter.sendPasswordResetEmail("", "", "", null);
        assertNotCaptured("?token=", "null");
        assertSafeDiagnostics(2);
    }

    @Test
    void configuredCredentialBearingBaseUrlIsNotReadIntoDiagnostics() {
        String credentialUrl = "https://synthetic-config-user:synthetic-config-secret@example.invalid/reset?key=synthetic-key";
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("dev"))
                .withPropertyValues("security.auth.reset-password-base-url=" + credentialUrl)
                .withUserConfiguration(LogEmailServiceImpl.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    context.getBean(LogEmailServiceImpl.class).sendPasswordResetEmail(RECIPIENT, NAME, TOKEN, Instant.now());
                });
        assertNotCaptured(credentialUrl, "synthetic-config-user", "synthetic-config-secret", "synthetic-key", TOKEN);
        assertSafeDiagnostics(1);
    }

    private void assertSafeDiagnostics(int expectedCount) {
        assertThat(captured.list.size()).isEqualTo(expectedCount);
        for (ILoggingEvent event : captured.list) {
            assertThat(event.getFormattedMessage().contains("no email was sent"))
                    .as("diagnostic makes mock non-delivery explicit").isTrue();
            assertThat(event.getArgumentArray() == null).as("no input is forwarded as logger arguments").isTrue();
            assertThat(event.getThrowableProxy() == null).as("no input is forwarded as a throwable").isTrue();
        }
    }

    private void assertNotCaptured(String... sensitiveValues) {
        for (ILoggingEvent event : captured.list) {
            String arguments = event.getArgumentArray() == null ? "" : Arrays.deepToString(event.getArgumentArray());
            String throwable = event.getThrowableProxy() == null ? "" : event.getThrowableProxy().getMessage();
            for (String value : sensitiveValues) {
                boolean leaked = event.getFormattedMessage().contains(value)
                        || event.getMessage().contains(value)
                        || arguments.contains(value)
                        || (throwable != null && throwable.contains(value));
                // Assert a boolean: failure reports must not repeat the captured credential.
                assertThat(leaked).as("credential must not reach any logging event field").isFalse();
            }
        }
    }
}
