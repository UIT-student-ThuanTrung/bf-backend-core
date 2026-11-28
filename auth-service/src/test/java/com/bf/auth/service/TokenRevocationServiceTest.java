package com.bf.auth.service;

import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.impl.TokenRevocationServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TokenRevocationServiceTest {
    final AccessRevocationStore store=mock(AccessRevocationStore.class);
    final AccessVerificationService verification=mock(AccessVerificationService.class);
    final PlatformTransactionManager manager=mock(PlatformTransactionManager.class);
    final UUID user=UUID.randomUUID();
    final Instant expiry=Instant.now().plusSeconds(3600);
    TokenRevocationServiceImpl service;
    @BeforeEach void setup() {
        lenient().when(manager.getTransaction(any(TransactionDefinition.class))).thenReturn(new SimpleTransactionStatus());
        service=new TokenRevocationServiceImpl(store,verification,manager);
    }
    void credential() {
        when(verification.credential("signed")).thenReturn(new AccessVerificationService.Credential(user,null,null,"key",expiry,0,null,false));
        when(store.now()).thenReturn(Instant.now());
    }
    @Test void logoutCommitsBeforeReturning() {
        credential();service.revokeToken("signed");verify(store).revokeToken("key",user,expiry);verify(manager).commit(any());
    }
    @Test void lostAcknowledgmentRetryUsesExactTombstoneWithoutBusinessAdmission() {
        credential();when(store.tombstoned("key")).thenReturn(true);service.revokeToken("signed");
        verify(verification,never()).verify(any(),any(),any(),any());verify(store).revokeToken("key",user,expiry);
    }
    @Test void commitFailureNeverReturnsSuccess() {
        credential();doThrow(new IllegalStateException("commit outcome unknown")).when(manager).commit(any());
        assertThatThrownBy(()->service.revokeToken("signed")).isInstanceOf(RevocationOperationException.class);
    }
    @Test void unverifiedTokenCannotWriteRevocation() {
        when(verification.credential("forged")).thenThrow(new RevocationOperationException(401));
        assertThatThrownBy(()->service.revokeToken("forged")).isInstanceOf(RevocationOperationException.class);
        verify(store,never()).revokeToken(any(),any(),any());
    }
    @Test void expiredReplayIsNotSuccessfulLogout() {
        credential();when(store.now()).thenReturn(expiry.plusSeconds(1));
        assertThatThrownBy(()->service.revokeToken("signed")).isInstanceOf(RevocationOperationException.class);
        verify(store,never()).revokeToken(any(),any(),any());
    }
    @Test void userRevocationUsesDurableStore() { service.revokeAllUserTokens(user);verify(store).revokeUser(user);verify(manager).commit(any()); }
    @Test void tenantRevocationUsesDurableStore() { service.revokeTenant(user);verify(store).revokeTenant(user); }
    @Test void unlockDoesNotDeleteDurableRevocation() { service.unrevokeTenant(user);verify(store,never()).revokeTenant(any()); }
    @Test void timestampOnlyLegacyVerificationCannotAuthorize() {
        assertThatThrownBy(()->service.isUserTokenRevoked(user,0)).isInstanceOf(RevocationOperationException.class);
        assertThatThrownBy(()->service.isTenantRevoked(user,0)).isInstanceOf(RevocationOperationException.class);
        assertThatThrownBy(()->service.isTokenRevoked("jti")).isInstanceOf(RevocationOperationException.class);
    }
}
