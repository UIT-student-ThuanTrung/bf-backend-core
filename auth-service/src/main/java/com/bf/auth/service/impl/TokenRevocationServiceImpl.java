package com.bf.auth.service.impl;

import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.AccessRevocationStore;
import com.bf.auth.service.AccessVerificationService;
import com.bf.auth.service.TokenRevocationService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

@Service
public class TokenRevocationServiceImpl implements TokenRevocationService {
    // Retained constants are legacy key names only, never an authority or fallback.
    public static final String BLACKLIST_PREFIX="blacklist:token:";
    public static final String USER_REVOCATION_PREFIX="blacklist:user:";
    public static final String TENANT_REVOCATION_PREFIX="blacklist:tenant:";
    private final AccessRevocationStore store;
    private final AccessVerificationService verification;
    private final TransactionTemplate writes;
    public TokenRevocationServiceImpl(AccessRevocationStore store,AccessVerificationService verification,PlatformTransactionManager manager) {
        this.store=store;this.verification=verification;writes=new TransactionTemplate(manager);
    }
    @Override public void revokeToken(String token) {
        var c=verification.credential(token);
        long started=System.nanoTime();
        try {
            // Replay admits only this cryptographically verified logout operation, until JWT expiry.
            writes.executeWithoutResult(tx->{
                store.boundNetworkDeadline(started,1000);
                if(!c.expiry().isAfter(store.now())) throw new RevocationOperationException(401);
                if(!store.tombstoned(c.key())) verification.verify(token,"POST","/api/v1/auth/logout","AUTH");
                store.boundNetworkDeadline(started,1000);
                store.revokeToken(c.key(),c.user(),c.expiry());
                store.boundNetworkDeadline(started,1000);
            });
        } catch(RevocationOperationException e) { throw e; }
        catch(RuntimeException e) { throw new RevocationOperationException(503); }
    }
    @Override public void revokeAllUserTokens(UUID user) { write(()->store.revokeUser(user)); }
    @Override public void revokeTenant(UUID tenant) { write(()->store.revokeTenant(tenant)); }
    @Override public void unrevokeTenant(UUID tenant) {
        // ACTIVE transition increments the durable tenant revision through the V13 trigger.
        if(tenant==null) throw new RevocationOperationException(401);
    }
    private void write(Runnable action) {
        try { writes.executeWithoutResult(tx->action.run()); }
        catch(RevocationOperationException e) { throw e; }
        catch(RuntimeException e) { throw new RevocationOperationException(503); }
    }
    @Override public boolean isTokenRevoked(String jti) { throw new RevocationOperationException(503); }
    @Override public boolean isUserTokenRevoked(UUID user,long issuedAt) { throw new RevocationOperationException(503); }
    @Override public boolean isTenantRevoked(UUID tenant,long issuedAt) { throw new RevocationOperationException(503); }
}
