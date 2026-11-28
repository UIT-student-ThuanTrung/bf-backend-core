package com.bf.auth.service;

import com.bf.auth.entity.PasswordResetToken;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.auth.repository.PasswordResetTokenRepository;
import com.bf.auth.service.impl.PasswordResetTokenServiceImpl;
import com.bf.common.exception.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: PasswordResetTokenService")
class PasswordResetTokenServiceTest {

    @Mock
    private PasswordResetTokenRepository passwordResetTokenRepository;

    @InjectMocks
    private PasswordResetTokenServiceImpl passwordResetTokenService;

    private User testUser;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(passwordResetTokenService, "resetTokenExpirationMinutes", 30);
        testUser = User.builder()
                .id(UUID.randomUUID())
                .username("owner@example.com")
                .email("owner@example.com")
                .fullName("Owner Test")
                .roleCode("OWNER")
                .status(UserStatus.ACTIVE)
                .build();
    }

    @Test
    @DisplayName("Sinh token: Lưu tokenHash (SHA-256) vào DB và trả về rawToken thô")
    void testGenerateAndSaveToken() {
        String rawToken = passwordResetTokenService.generateAndSaveToken(testUser);

        assertThat(rawToken).isNotNull().isNotBlank();

        ArgumentCaptor<PasswordResetToken> captor = ArgumentCaptor.forClass(PasswordResetToken.class);
        verify(passwordResetTokenRepository).save(captor.capture());

        PasswordResetToken savedToken = captor.getValue();
        assertThat(savedToken.getUserId()).isEqualTo(testUser.getId());
        assertThat(savedToken.isUsed()).isFalse();
        assertThat(savedToken.getTokenHash()).isEqualTo(PasswordResetTokenServiceImpl.hashToken(rawToken));
        assertThat(savedToken.getExpiresAt()).isAfter(Instant.now());
    }

    @Test
    @DisplayName("Xác thực token: Trả về thực thể khi rawToken hợp lệ")
    void testValidateToken_Success() {
        String rawToken = "valid-raw-token-123456";
        String tokenHash = PasswordResetTokenServiceImpl.hashToken(rawToken);

        PasswordResetToken existingToken = PasswordResetToken.builder()
                .id(UUID.randomUUID())
                .userId(testUser.getId())
                .tokenHash(tokenHash)
                .expiresAt(Instant.now().plus(30, ChronoUnit.MINUTES))
                .used(false)
                .build();

        when(passwordResetTokenRepository.lockByTokenHash(tokenHash)).thenReturn(Optional.of(existingToken));
        when(passwordResetTokenRepository.consumeIfUsable(existingToken.getId(), existingToken.getUserId(), tokenHash)).thenReturn(1);

        UUID validated = passwordResetTokenService.consumeToken(rawToken);

        assertThat(validated).isNotNull();
        assertThat(validated).isEqualTo(testUser.getId());
    }

    @Test
    @DisplayName("Xác thực token: Ném BadRequestException khi token không tồn tại, đã dùng hoặc hết hạn")
    void testValidateToken_NotFoundOrExpired() {
        String rawToken = "invalid-or-expired-token";
        String tokenHash = PasswordResetTokenServiceImpl.hashToken(rawToken);

        when(passwordResetTokenRepository.lockByTokenHash(tokenHash)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> passwordResetTokenService.consumeToken(rawToken))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Invalid or expired password reset link");
    }

    @Test
    @DisplayName("Xác thực token: Ném BadRequestException khi rawToken rỗng")
    void testValidateToken_BlankRawToken() {
        assertThatThrownBy(() -> passwordResetTokenService.consumeToken(""))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Invalid or expired password reset link");
    }

    @Test
    void usedOrExpiredTokenCannotConsume() {
        String raw = "used-or-expired";
        String hash = PasswordResetTokenServiceImpl.hashToken(raw);
        PasswordResetToken token = PasswordResetToken.builder().id(UUID.randomUUID()).userId(testUser.getId()).build();
        when(passwordResetTokenRepository.lockByTokenHash(hash)).thenReturn(Optional.of(token));
        when(passwordResetTokenRepository.consumeIfUsable(token.getId(), token.getUserId(), hash)).thenReturn(0);
        assertThatThrownBy(() -> passwordResetTokenService.consumeToken(raw))
                .isInstanceOf(BadRequestException.class).hasMessage("Invalid or expired password reset link");
        verify(passwordResetTokenRepository, never()).save(any());
    }

    @Test
    void nullTokenCannotConsume() {
        assertThatThrownBy(() -> passwordResetTokenService.consumeToken(null)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(passwordResetTokenRepository);
    }

    @Test
    @DisplayName("Kiểm tra tính hợp lệ isTokenValid")
    void testIsTokenValid() {
        String rawToken = "raw-check-token";
        String tokenHash = PasswordResetTokenServiceImpl.hashToken(rawToken);

        when(passwordResetTokenRepository.findByTokenHashAndUsedFalseAndExpiresAtAfter(eq(tokenHash), any(Instant.class)))
                .thenReturn(Optional.of(new PasswordResetToken()));

        assertThat(passwordResetTokenService.isTokenValid(rawToken)).isTrue();

        when(passwordResetTokenRepository.findByTokenHashAndUsedFalseAndExpiresAtAfter(eq(tokenHash), any(Instant.class)))
                .thenReturn(Optional.empty());

        assertThat(passwordResetTokenService.isTokenValid(rawToken)).isFalse();
        assertThat(passwordResetTokenService.isTokenValid(null)).isFalse();
    }
}
