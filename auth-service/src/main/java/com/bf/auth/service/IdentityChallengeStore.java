package com.bf.auth.service;

import com.bf.auth.exception.IdentityOperationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

@Repository
public class IdentityChallengeStore {
    private final JdbcTemplate jdbc;

    public IdentityChallengeStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public record Challenge(String hash, UUID userId, String purpose, long revision,
                            Instant expiresAt, Instant consumedAt, String operationMac, String receipt) {
        @Override public String toString() { return "IdentityChallenge[REDACTED]"; }
    }

    public Instant now() {
        return jdbc.queryForObject("select clock_timestamp()", Timestamp.class).toInstant();
    }

    public long lockState(UUID user) {
        jdbc.update("insert into auth_identity_state(user_id) values (?) on conflict do nothing", user);
        return jdbc.queryForObject("select revision from auth_identity_state where user_id=? for update",
                Long.class, user);
    }

    public void issue(String hash, UUID user, String purpose, long revision, Instant deadline) {
        jdbc.update("""
                insert into auth_identity_challenges(proof_hash,user_id,purpose,security_revision,expires_at)
                values (?,?,?,?,?)
                """, hash, user, purpose, revision, Timestamp.from(deadline));
    }

    public Challenge find(String hash, boolean lock) {
        var rows = jdbc.query("""
                select proof_hash,user_id,purpose,security_revision,expires_at,consumed_at,operation_mac,safe_receipt
                from auth_identity_challenges where proof_hash=?
                """ + (lock ? " for update" : ""), (rs, row) -> new Challenge(rs.getString(1),
                rs.getObject(2, UUID.class), rs.getString(3), rs.getLong(4), rs.getTimestamp(5).toInstant(),
                rs.getTimestamp(6) == null ? null : rs.getTimestamp(6).toInstant(), rs.getString(7), rs.getString(8)), hash);
        if (rows.isEmpty()) throw new IdentityOperationException(401, "INVALID_IDENTITY_PROOF");
        return rows.getFirst();
    }

    public void completeRegistration(String hash, long revision, String fingerprint, String receipt) {
        int changed = jdbc.update("""
                update auth_identity_challenges set consumed_at=clock_timestamp(),security_revision=?,
                operation_mac=?,safe_receipt=? where proof_hash=? and consumed_at is null
                and expires_at>clock_timestamp() and purpose='FIRST_STORE'
                """, revision, fingerprint, receipt, hash);
        if (changed != 1) throw new IdentityOperationException(401, "INVALID_IDENTITY_PROOF");
    }

    public record MfaChallenge(String hash, UUID userId, String purpose, long revision, UUID episodeId,
                               UUID bootstrapId, Instant deadline, Instant consumedAt, int failures,
                               String pendingFactor) {
        @Override public String toString() { return "MfaChallenge[REDACTED]"; }
    }
    public record Episode(UUID id, Instant deadline, int failures) {}
    public record Bootstrap(UUID id, long revision, Instant deadline) {}

    public Episode episode(UUID actor, boolean create) {
        var rows = jdbc.query("select episode_id,expires_at,failures from auth_mfa_episodes where user_id=? for update",
                (rs,n) -> new Episode(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant(),rs.getInt(3)), actor);
        Instant current = now();
        if (create && (rows.isEmpty() || !rows.getFirst().deadline().isAfter(current))) {
            UUID id = UUID.randomUUID();
            Instant deadline = current.plusSeconds(300);
            jdbc.update("""
                    insert into auth_mfa_episodes(user_id,episode_id,created_at,expires_at,failures) values (?,?,?,?,0)
                    on conflict(user_id) do update set episode_id=excluded.episode_id,created_at=excluded.created_at,
                    expires_at=excluded.expires_at,failures=0
                    """, actor,id,Timestamp.from(current),Timestamp.from(deadline));
            return new Episode(id,deadline,0);
        }
        if (rows.isEmpty()) throw new IdentityOperationException(401,"INVALID_MFA_CHALLENGE");
        return rows.getFirst();
    }

    public Bootstrap bootstrap(UUID actor,long revision) {
        var rows = jdbc.query("""
                select id,security_revision,expires_at from auth_mfa_bootstrap_authorizations
                where user_id=? and security_revision=? and consumed_at is null and expires_at>clock_timestamp()
                order by expires_at,id limit 1 for update
                """, (rs,n) -> new Bootstrap(rs.getObject(1,UUID.class),rs.getLong(2),rs.getTimestamp(3).toInstant()), actor,revision);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public boolean bootstrapValid(UUID id,UUID actor,long revision) {
        return !jdbc.queryForList("""
                select id from auth_mfa_bootstrap_authorizations where id=? and user_id=?
                and security_revision=? and consumed_at is null and expires_at>clock_timestamp() for update
                """, UUID.class,id,actor,revision).isEmpty();
    }

    public void issueMfa(String hash,UUID actor,String purpose,long revision,Episode episode,Bootstrap bootstrap) {
        jdbc.update("update auth_mfa_challenges set consumed_at=clock_timestamp() where user_id=? and consumed_at is null",actor);
        Instant deadline = bootstrap != null && bootstrap.deadline().isBefore(episode.deadline())
                ? bootstrap.deadline() : episode.deadline();
        jdbc.update("""
                insert into auth_mfa_challenges(proof_hash,user_id,purpose,security_revision,episode_id,bootstrap_id,expires_at)
                values (?,?,?,?,?,?,?)
                """,hash,actor,purpose,revision,episode.id(),bootstrap==null ? null : bootstrap.id(),Timestamp.from(deadline));
    }

    public MfaChallenge mfa(String hash,boolean lock) {
        var rows = jdbc.query("""
                select proof_hash,user_id,purpose,security_revision,episode_id,bootstrap_id,expires_at,consumed_at,
                failures,pending_factor from auth_mfa_challenges where proof_hash=?
                """ + (lock ? " for update" : ""), (rs,n) -> new MfaChallenge(rs.getString(1),rs.getObject(2,UUID.class),
                rs.getString(3),rs.getLong(4),rs.getObject(5,UUID.class),rs.getObject(6,UUID.class),
                rs.getTimestamp(7).toInstant(),rs.getTimestamp(8)==null ? null : rs.getTimestamp(8).toInstant(),
                rs.getInt(9),rs.getString(10)),hash);
        if(rows.isEmpty())throw new IdentityOperationException(401,"INVALID_MFA_CHALLENGE");
        return rows.getFirst();
    }

    public void pending(String hash,String ciphertext) {
        if(jdbc.update("""
                update auth_mfa_challenges c set pending_factor=? where proof_hash=? and purpose='MFA_INITIAL_ENROLL'
                and consumed_at is null and pending_factor is null and expires_at>clock_timestamp()
                and exists(select 1 from auth_mfa_bootstrap_authorizations b where b.id=c.bootstrap_id
                and b.user_id=c.user_id and b.security_revision=c.security_revision
                and b.consumed_at is null and b.expires_at>clock_timestamp())
                and exists(select 1 from auth_mfa_episodes e where e.user_id=c.user_id
                and e.episode_id=c.episode_id and e.failures<5 and e.expires_at>clock_timestamp())
                """,ciphertext,hash)!=1)throw new IdentityOperationException(401,"INVALID_MFA_CHALLENGE");
    }

    public String factor(UUID actor) {
        var rows=jdbc.query("select ciphertext from auth_mfa_factors where user_id=?", (rs,n)->rs.getString(1),actor);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public void installFactor(UUID actor,String ciphertext) {
        // INSERT only. Existing factors cannot be replaced by this enrollment operation.
        jdbc.update("insert into auth_mfa_factors(user_id,ciphertext) values (?,?)",actor,ciphertext);
    }

    public int failed(MfaChallenge challenge) {
        int episode=jdbc.update("update auth_mfa_episodes set failures=failures+1 where user_id=? and episode_id=? and failures<5",
                challenge.userId(),challenge.episodeId());
        int changed=jdbc.update("update auth_mfa_challenges set failures=failures+1 where proof_hash=? and failures<5 and consumed_at is null",
                challenge.hash());
        if(episode!=1 || changed!=1)throw new IdentityOperationException(429,"MFA_ATTEMPTS_EXHAUSTED");
        return jdbc.queryForObject("select failures from auth_mfa_episodes where user_id=?",Integer.class,challenge.userId());
    }

    public void consumeMfa(MfaChallenge challenge) {
        int changed=jdbc.update("""
                update auth_mfa_challenges c set consumed_at=clock_timestamp()
                where proof_hash=? and consumed_at is null and expires_at>clock_timestamp() and failures<5
                and exists(select 1 from auth_mfa_episodes e where e.user_id=c.user_id and e.episode_id=c.episode_id
                and e.failures<5 and e.expires_at>clock_timestamp())
                """,challenge.hash());
        if(changed!=1)throw new IdentityOperationException(401,"INVALID_MFA_CHALLENGE");
    }

    public void consumeBootstrap(MfaChallenge challenge) {
        if(jdbc.update("""
                update auth_mfa_bootstrap_authorizations set consumed_at=clock_timestamp()
                where id=? and user_id=? and security_revision=? and consumed_at is null and expires_at>clock_timestamp()
                """,challenge.bootstrapId(),challenge.userId(),challenge.revision())!=1)
            throw new IdentityOperationException(403,"MFA_BOOTSTRAP_AUTHORIZATION_REQUIRED");
    }
}
