package com.bf.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.bf.auth.repository.TenantRepository;
import com.bf.auth.repository.UserRepository;
import com.bf.auth.service.impl.LogEmailServiceImpl;
import com.bf.auth.service.impl.OwnerAuthServiceImpl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;

class EmailServiceWiringTest {

    @ParameterizedTest
    @ValueSource(strings = {"local", "dev", "test"})
    void explicitNonProductionProfileWiresMockAndActualConsumer(String profile) {
        withOwnerService(profile)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed().hasSingleBean(EmailService.class);
                            assertThat(context.getBean(EmailService.class))
                                    .isInstanceOf(LogEmailServiceImpl.class);
                            assertThat(context).hasSingleBean(OwnerAuthServiceImpl.class);
                        });
    }

    @Test
    void noActiveProfileDoesNotProvideMock() {
        adapterContext()
                .run(
                        context -> {
                            assertThat(context).hasNotFailed().doesNotHaveBean(EmailService.class);
                        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"default", "prod", "production", "staging", "custom"})
    void otherProfilesDoNotProvideMock(String profile) {
        adapterContext(profile)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed().doesNotHaveBean(EmailService.class);
                        });
    }

    @ParameterizedTest
    @CsvSource({"dev,prod", "test,production", "local,prod", "dev,production"})
    void productionProfileVetoesMockEvenWithNonProductionProfile(String first, String second) {
        adapterContext(first, second)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed().doesNotHaveBean(EmailService.class);
                        });
    }

    @Test
    void noProfileFailsActualConsumerWiringWithoutReplacement() {
        withOwnerService()
                .run(
                        context -> {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure())
                                    .hasRootCauseInstanceOf(NoSuchBeanDefinitionException.class)
                                    .hasStackTraceContaining(EmailService.class.getName());
                        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"prod", "production", "staging"})
    void missingAdapterFailsActualConsumerWiring(String profile) {
        withOwnerService(profile)
                .run(
                        context -> {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure())
                                    .hasRootCauseInstanceOf(NoSuchBeanDefinitionException.class)
                                    .hasStackTraceContaining(EmailService.class.getName());
                        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"default", "prod", "production"})
    void explicitReplacementWiresConsumerWithoutEnablingMock(String profile) {
        EmailService replacement = new InMemoryEmailService();
        withOwnerService(profile)
                .withBean(EmailService.class, () -> replacement)
                .run(
                        context -> {
                            assertThat(context).hasNotFailed().hasSingleBean(EmailService.class);
                            assertThat(context.getBean(EmailService.class)).isSameAs(replacement);
                            assertThat(context)
                                    .doesNotHaveBean(LogEmailServiceImpl.class)
                                    .hasSingleBean(OwnerAuthServiceImpl.class);
                        });
    }

    private ApplicationContextRunner adapterContext(String... profiles) {
        return new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles(profiles))
                .withUserConfiguration(LogEmailServiceImpl.class);
    }

    private ApplicationContextRunner withOwnerService(String... profiles) {
        return adapterContext(profiles)
                .withUserConfiguration(OwnerAuthServiceImpl.class)
                .withBean(UserRepository.class, () -> mock(UserRepository.class))
                .withBean(TenantRepository.class, () -> mock(TenantRepository.class))
                .withBean(PasswordEncoder.class, () -> mock(PasswordEncoder.class))
                .withBean(JwtTokenService.class, () -> mock(JwtTokenService.class))
                .withBean(LoginAttemptService.class, () -> mock(LoginAttemptService.class))
                .withBean(AuthSqlScope.class, () -> mock(AuthSqlScope.class))
                .withBean(OwnerMfaService.class, () -> mock(OwnerMfaService.class))
                .withBean(
                        PasswordResetTokenService.class,
                        () -> mock(PasswordResetTokenService.class))
                .withBean(TokenRevocationService.class, () -> mock(TokenRevocationService.class));
    }

    // Test-only replacement for dependency wiring, not evidence of SMTP/provider delivery.
    private static final class InMemoryEmailService implements EmailService {
        @Override
        public void sendLoginLockoutEmail(
                String toEmail, String recipientName, Instant lockedUntil) {}

        @Override
        public void sendPasswordResetEmail(
                String toEmail, String recipientName, String rawToken, Instant expiresAt) {}
    }
}
