package com.bf.auth.repository;

import com.bf.auth.entity.PasswordResetToken;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.UserStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DisplayName("Repository Test: PasswordResetTokenRepository")
class PasswordResetTokenRepositoryTest {

    @Autowired
    private PasswordResetTokenRepository passwordResetTokenRepository;

    @Autowired
    private UserRepository userRepository;

    private User testUser;

    @BeforeEach
    void setUp() {
        testUser = userRepository.save(User.builder()
                .username("testowner@example.com")
                .email("testowner@example.com")
                .fullName("Test Owner")
                .roleCode("OWNER")
                .status(UserStatus.ACTIVE)
                .build());
    }

    @Test
    @DisplayName("Lưu và tìm kiếm reset token theo token hash")
    void testSaveAndFindByTokenHash() {
        String tokenHash = "abc123hashvalue456";
        Instant expiresAt = Instant.now().plus(30, ChronoUnit.MINUTES);

        PasswordResetToken token = PasswordResetToken.builder()
                .userId(testUser.getId())
                .tokenHash(tokenHash)
                .expiresAt(expiresAt)
                .used(false)
                .build();

        PasswordResetToken saved = passwordResetTokenRepository.save(token);
        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getCreatedAt()).isNotNull();

        Optional<PasswordResetToken> found = passwordResetTokenRepository.findByTokenHash(tokenHash);
        assertThat(found).isPresent();
        assertThat(found.get().getUserId()).isEqualTo(testUser.getId());
        assertThat(found.get().isUsed()).isFalse();
    }

    @Test
    @DisplayName("Tìm kiếm token hợp lệ: chưa dùng và chưa hết hạn")
    void testFindByTokenHashAndUsedFalseAndExpiresAtAfter() {
        String validHash = "validhash789";
        PasswordResetToken validToken = PasswordResetToken.builder()
                .userId(testUser.getId())
                .tokenHash(validHash)
                .expiresAt(Instant.now().plus(15, ChronoUnit.MINUTES))
                .used(false)
                .build();
        passwordResetTokenRepository.save(validToken);

        String expiredHash = "expiredhash111";
        PasswordResetToken expiredToken = PasswordResetToken.builder()
                .userId(testUser.getId())
                .tokenHash(expiredHash)
                .expiresAt(Instant.now().minus(5, ChronoUnit.MINUTES))
                .used(false)
                .build();
        passwordResetTokenRepository.save(expiredToken);

        String usedHash = "usedhash222";
        PasswordResetToken usedToken = PasswordResetToken.builder()
                .userId(testUser.getId())
                .tokenHash(usedHash)
                .expiresAt(Instant.now().plus(15, ChronoUnit.MINUTES))
                .used(true)
                .usedAt(Instant.now())
                .build();
        passwordResetTokenRepository.save(usedToken);

        // Chỉ tìm thấy validToken
        Optional<PasswordResetToken> active = passwordResetTokenRepository
                .findByTokenHashAndUsedFalseAndExpiresAtAfter(validHash, Instant.now());
        assertThat(active).isPresent();

        // Không tìm thấy token hết hạn
        Optional<PasswordResetToken> expired = passwordResetTokenRepository
                .findByTokenHashAndUsedFalseAndExpiresAtAfter(expiredHash, Instant.now());
        assertThat(expired).isEmpty();

        // Không tìm thấy token đã dùng
        Optional<PasswordResetToken> used = passwordResetTokenRepository
                .findByTokenHashAndUsedFalseAndExpiresAtAfter(usedHash, Instant.now());
        assertThat(used).isEmpty();
    }
}
