package com.bf.order.domain;

import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class TakeawayPolicyTest {
    final UUID tenant=UUID.randomUUID(),branch=UUID.randomUUID();
    TakeawayPolicy policy(String timezone,LocalTime start){return new TakeawayPolicy(tenant,branch,true,timezone,start,1,9999999999L,"p1",
            Instant.parse("2020-01-01T00:00:00Z"),Instant.parse("2030-01-01T00:00:00Z"),false,null);}
    @Test void usesAuthoritativeTimezoneAndCutoffRatherThanUtcOrShift(){
        var policy=policy("Asia/Ho_Chi_Minh",LocalTime.of(4,0));
        assertThat(policy.queueContext(tenant,branch,Instant.parse("2026-11-15T18:00:00Z")).businessDate()).isEqualTo(LocalDate.of(2026,11,15));
        assertThat(policy.queueContext(tenant,branch,Instant.parse("2026-11-15T21:00:00Z")).businessDate()).isEqualTo(LocalDate.of(2026,11,16));
    }
    @Test void explicitMidnightPolicyIsSupportedWithoutBeingADefault(){
        var p=policy("Asia/Ho_Chi_Minh",LocalTime.MIDNIGHT);
        assertThat(p.queueContext(tenant,branch,Instant.parse("2026-11-15T17:00:00Z")).businessDate()).isEqualTo(LocalDate.of(2026,11,16));
    }
    @Test void dstOverlapCannotMoveBusinessDateBackwards(){
        var p=policy("America/New_York",LocalTime.of(1,30));
        assertThat(p.queueContext(tenant,branch,Instant.parse("2026-11-01T05:45:00Z")).businessDate()).isEqualTo(LocalDate.of(2026,11,1));
        assertThat(p.queueContext(tenant,branch,Instant.parse("2026-11-01T06:15:00Z")).businessDate()).isEqualTo(LocalDate.of(2026,11,1));
    }
    @Test void dstGapUsesTheNextValidBoundary(){
        var p=policy("Europe/Berlin",LocalTime.of(2,30));
        assertThat(p.queueContext(tenant,branch,Instant.parse("2026-03-29T01:29:59Z")).businessDate()).isEqualTo(LocalDate.of(2026,3,28));
        assertThat(p.queueContext(tenant,branch,Instant.parse("2026-03-29T01:30:00Z")).businessDate()).isEqualTo(LocalDate.of(2026,3,29));
    }
    @Test void refusesExpiredWrongScopeAndDisabledContactCollection(){
        var p=policy("UTC",LocalTime.MIDNIGHT);
        assertThatThrownBy(()->p.queueContext(UUID.randomUUID(),branch,Instant.now())).hasMessage("INVALID_BRANCH_POLICY");
        assertThatThrownBy(()->p.queueContext(tenant,branch,Instant.parse("2030-01-01T00:00:00Z"))).hasMessage("BRANCH_POLICY_EXPIRED");
        assertThatThrownBy(()->p.requireContactRetention(tenant,branch,Instant.now())).hasMessage("CONTACT_COLLECTION_DISABLED");
    }
    @Test void requiresExplicitPolicyAndFiniteQueueAndRetentionBounds(){
        assertThatThrownBy(()->policy(null,LocalTime.MIDNIGHT)).hasMessage("INVALID_BRANCH_POLICY");
        assertThatThrownBy(()->policy("UTC",null)).hasMessage("INVALID_BRANCH_POLICY");
        for(long limit:List.of(0L,10000000000L))assertThatThrownBy(()->new TakeawayPolicy(tenant,branch,true,"UTC",LocalTime.MIDNIGHT,1,limit,
                "p",Instant.now().minusSeconds(1),Instant.now().plusSeconds(10),false,null)).hasMessage("INVALID_BRANCH_POLICY");
        var badContact=new TakeawayPolicy(tenant,branch,true,"UTC",LocalTime.MIDNIGHT,1,100,
                "p",Instant.now().minusSeconds(1),Instant.now().plusSeconds(10),true,8);
        assertThatCode(()->badContact.queueContext(tenant,branch,Instant.now())).doesNotThrowAnyException();
        assertThatThrownBy(()->badContact.requireContactRetention(tenant,branch,Instant.now())).hasMessage("CONTACT_POLICY_INVALID");
    }
}
