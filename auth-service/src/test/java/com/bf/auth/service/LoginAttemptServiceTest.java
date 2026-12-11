package com.bf.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.impl.LoginAttemptServiceImpl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: LoginAttemptService")
class LoginAttemptServiceTest {

    @Mock private StringRedisTemplate redisTemplate;

    @Mock private ValueOperations<String, String> valueOperations;

    @InjectMocks private LoginAttemptServiceImpl loginAttemptService;

    private static final String TEST_EMAIL = "owner@trasuatac.com";

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(loginAttemptService, "maxFailedAttempts", 5);
        ReflectionTestUtils.setField(loginAttemptService, "lockoutDurationMinutes", 15);
    }

    @Test
    @DisplayName("Redis sẵn sàng: Ghi nhận 1 lần sai -> Tăng counter và đặt TTL")
    void testRecordLoginFailure_FirstAttempt_Redis() {
        when(redisTemplate.hasKey(LoginAttemptServiceImpl.LOCKOUT_PREFIX + TEST_EMAIL))
                .thenReturn(false);
        when(redisTemplate.execute(any(DefaultRedisScript.class), anyList(), eq("5"), eq("900")))
                .thenReturn(1L);

        loginAttemptService.recordLoginFailure(TEST_EMAIL);

        verify(redisTemplate)
                .execute(
                        any(DefaultRedisScript.class),
                        eq(
                                List.of(
                                        LoginAttemptServiceImpl.ATTEMPTS_PREFIX + TEST_EMAIL,
                                        LoginAttemptServiceImpl.LOCKOUT_PREFIX + TEST_EMAIL)),
                        eq("5"),
                        eq("900"));
    }

    @Test
    @DisplayName("Redis sẵn sàng: Ghi nhận lần sai thứ 5 -> Khóa tạm thời và xóa counter")
    void testRecordLoginFailure_FifthAttempt_LocksAccount_Redis() {
        when(redisTemplate.hasKey(LoginAttemptServiceImpl.LOCKOUT_PREFIX + TEST_EMAIL))
                .thenReturn(false);
        when(redisTemplate.execute(any(DefaultRedisScript.class), anyList(), eq("5"), eq("900")))
                .thenReturn(5L);

        loginAttemptService.recordLoginFailure(TEST_EMAIL);

        verify(redisTemplate).execute(any(DefaultRedisScript.class), anyList(), eq("5"), eq("900"));
    }

    @Test
    void redisOutageCannotCreateAFreshLocalBudget() {
        when(redisTemplate.hasKey(LoginAttemptServiceImpl.LOCKOUT_PREFIX + TEST_EMAIL))
                .thenThrow(new IllegalStateException("Owned test outage"));
        assertThatThrownBy(() -> loginAttemptService.isBlocked(TEST_EMAIL))
                .isInstanceOf(RevocationOperationException.class);
        assertThatThrownBy(() -> loginAttemptService.recordLoginFailure(TEST_EMAIL))
                .isInstanceOf(RevocationOperationException.class);
    }

    @Test
    @DisplayName("Redis sẵn sàng: Kiểm tra tài khoản bị khóa")
    void testIsBlocked_Redis() {
        when(redisTemplate.hasKey(LoginAttemptServiceImpl.LOCKOUT_PREFIX + TEST_EMAIL))
                .thenReturn(true);

        boolean blocked = loginAttemptService.isBlocked(TEST_EMAIL);

        assertThat(blocked).isTrue();
    }

    @Test
    @DisplayName("Redis sẵn sàng: Đăng nhập thành công -> Xóa counter và khóa")
    void testRecordLoginSuccess_Redis() {
        loginAttemptService.recordLoginSuccess(TEST_EMAIL);

        verify(redisTemplate).delete(LoginAttemptServiceImpl.ATTEMPTS_PREFIX + TEST_EMAIL);
        verify(redisTemplate).delete(LoginAttemptServiceImpl.LOCKOUT_PREFIX + TEST_EMAIL);
    }

    @Test
    @DisplayName("Fallback In-Memory: Không có Redis -> Đếm 5 lần và khóa tài khoản")
    void testInMemoryFallback_LockoutAfterFiveAttempts() {
        // Tắt Redis bằng cách set null
        ReflectionTestUtils.setField(loginAttemptService, "redisTemplate", null);

        assertThat(loginAttemptService.isBlocked(TEST_EMAIL)).isFalse();

        // 4 lần đầu chưa bị khóa
        for (int i = 1; i <= 4; i++) {
            loginAttemptService.recordLoginFailure(TEST_EMAIL);
            assertThat(loginAttemptService.isBlocked(TEST_EMAIL)).isFalse();
            assertThat(loginAttemptService.getFailedAttempts(TEST_EMAIL)).isEqualTo(i);
        }

        // Lần thứ 5 bị khóa
        loginAttemptService.recordLoginFailure(TEST_EMAIL);
        assertThat(loginAttemptService.isBlocked(TEST_EMAIL)).isTrue();
        assertThat(loginAttemptService.getRemainingLockoutSeconds(TEST_EMAIL)).isGreaterThan(0L);

        // Đăng nhập thành công xóa khóa
        loginAttemptService.recordLoginSuccess(TEST_EMAIL);
        assertThat(loginAttemptService.isBlocked(TEST_EMAIL)).isFalse();
        assertThat(loginAttemptService.getFailedAttempts(TEST_EMAIL)).isEqualTo(0);
    }

    @Test
    @DisplayName("Email chuẩn hóa không phân biệt hoa thường")
    void testEmailNormalization() {
        ReflectionTestUtils.setField(loginAttemptService, "redisTemplate", null);

        loginAttemptService.recordLoginFailure("Owner@TraSuaTac.COM");
        assertThat(loginAttemptService.getFailedAttempts("owner@trasuatac.com")).isEqualTo(1);
    }
}
