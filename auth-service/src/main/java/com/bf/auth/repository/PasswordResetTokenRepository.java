package com.bf.auth.repository;

import com.bf.auth.entity.PasswordResetToken;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PasswordResetTokenRepository extends JpaRepository<PasswordResetToken, UUID> {

    Optional<PasswordResetToken> findByTokenHash(String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select token from PasswordResetToken token where token.tokenHash = :hash")
    Optional<PasswordResetToken> lockByTokenHash(@Param("hash") String hash);

    // Execute AFTER obtaining the row lock: expiry is checked after any lock wait.
    @Modifying
    @Query(value = """
            update password_reset_tokens set used = true, used_at = clock_timestamp()
            where id = :id and user_id = :userId and token_hash = :hash
              and used = false and expires_at > clock_timestamp()
            """, nativeQuery = true)
    int consumeIfUsable(@Param("id") UUID id, @Param("userId") UUID userId, @Param("hash") String hash);

    Optional<PasswordResetToken> findByTokenHashAndUsedFalseAndExpiresAtAfter(String tokenHash, Instant now);

    void deleteByExpiresAtBefore(Instant now);
}
