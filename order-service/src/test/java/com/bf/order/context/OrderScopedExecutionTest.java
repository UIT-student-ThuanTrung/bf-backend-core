package com.bf.order.context;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.order.security.OrderDownstreamHeaders;
import com.bf.order.security.OrderScope;
import com.bf.order.security.TenantBranchScope;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.assertj.core.api.Assertions.*;

class OrderScopedExecutionTest {
    static OrderScope scope(){return new OrderScope(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),OrderScope.Role.CASHIER);}
    @AfterEach void clear(){OrderScopeContext.clear();TransactionSynchronizationManager.clear();}

    @Test void emptyOrMalformedRosterCannotAuthorizeJobs(){
        assertThatThrownBy(()->new OrderJobExecutor("").execute(scope(),()->"wrong")).isInstanceOf(SecurityException.class);
        assertThatThrownBy(()->new OrderJobExecutor("not-a-scope")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->OrderScopeContext.require()).isInstanceOf(IllegalStateException.class);
    }

    @Test void nestedJobRestoresScopeAndCommonContextAfterFailure(){
        var a=scope();var b=scope();
        var jobs=new OrderJobExecutor(b.tenantId()+":"+b.branchId());
        OrderScopeContext.call(a,()->{
            assertThatThrownBy(()->jobs.execute(b,()->{assertThat(OrderScopeContext.require()).isEqualTo(b);throw new IllegalArgumentException("fixture");}))
                .isInstanceOf(IllegalArgumentException.class);
            assertThat(OrderScopeContext.require()).isEqualTo(a);
            assertThat(TenantContextHolder.getBranchId()).isEqualTo(a.branchId());return null;
        });
        assertThat(OrderScopeContext.current()).isNull();assertThat(TenantContextHolder.getTenantId()).isNull();
    }

    @Test void rejectsScopeSwitchInsideActiveTransaction(){
        OrderScopeContext.call(scope(),()->{
            TransactionSynchronizationManager.setActualTransactionActive(true);
            try {assertThatThrownBy(()->OrderScopeContext.call(scope(),()->null)).isInstanceOf(IllegalStateException.class);}
            finally {TransactionSynchronizationManager.setActualTransactionActive(false);}return null;
        });
    }

    @Test void reusedWorkerDoesNotInheritScopeAndRestoresAfterFailure()throws Exception{
        var a=scope();var b=scope();var jobs=new OrderJobExecutor(a.tenantId()+":"+a.branchId()+","+b.tenantId()+":"+b.branchId());
        try(var pool=Executors.newSingleThreadExecutor()){
            for(var s: new OrderScope[]{a,b,a}){
                assertThat(pool.submit(()->jobs.execute(s,()->OrderScopeContext.require().tenantId())).get()).isEqualTo(s.tenantId());
                assertThat(pool.submit(OrderScopeContext::current).get()).isNull();
            }
            assertThatThrownBy(()->pool.submit(()->jobs.execute(a,()->{throw new IllegalArgumentException("fixture");})).get()).hasCauseInstanceOf(IllegalArgumentException.class);
            assertThat(pool.submit(OrderScopeContext::current).get()).isNull();
            assertThat(pool.submit(TenantContextHolder::getTenantId).get()).isNull();
        }
    }

    @Test void downstreamUsesOnlyTrustedScopeAndExplicitTargetCredential(){
        var outgoing = new OrderDownstreamHeaders("qa-gateway-only");
        assertThatThrownBy(()->outgoing.forTarget("qa-target-only")).isInstanceOf(IllegalStateException.class);
        var a=scope();OrderScopeContext.call(a,()->{
            var headers=outgoing.forTarget("qa-target-only");
            assertThat(headers.getFirst("X-Tenant-Id")).isEqualTo(a.tenantId().toString());
            assertThat(headers.getFirst("X-Branch-Id")).isEqualTo(a.branchId().toString());
            assertThat(headers.getFirst("X-Internal-Secret")).isEqualTo("qa-target-only");
            assertThat(headers.headerNames()).doesNotContain("Authorization","X-User-Role","Cookie");
            assertThatThrownBy(()->outgoing.forTarget(" ")).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(()->outgoing.forTarget("qa-gateway-only")).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(()->outgoing.forTarget("bad\r\nheader")).isInstanceOf(IllegalArgumentException.class);return null;
        });
    }

    @Test void internalScopeProvidesTenantBranchWithoutUserPrincipalAndRestoresAfter(){
        var tb = new TenantBranchScope(UUID.randomUUID(), UUID.randomUUID());
        OrderScopeContext.callInternal(tb, () -> {
            assertThat(OrderScopeContext.requireTenantBranch()).isEqualTo(tb);
            assertThat(OrderScopeContext.current()).isNull();
            assertThatThrownBy(OrderScopeContext::require).isInstanceOf(IllegalStateException.class);
            assertThat(TenantContextHolder.getTenantId()).isEqualTo(tb.tenantId());
            assertThat(TenantContextHolder.getBranchId()).isEqualTo(tb.branchId());
            return null;
        });
        assertThat(OrderScopeContext.currentTenantBranch()).isNull();
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(TenantContextHolder.getBranchId()).isNull();
    }
}
