package com.bf.table.service;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.dto.event.TableStatusChangedMessage;
import com.bf.table.dto.request.UpdateTableRequest;
import com.bf.table.entity.Area;
import com.bf.table.entity.DiningTable;
import com.bf.table.repository.AreaRepository;
import com.bf.table.repository.DiningTableRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Actual proxied services, publisher, JPA transaction manager and H2; only transport/Redis projection are doubles. */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:realtimetransactions;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"})
@ActiveProfiles("test")
@DirtiesContext
class TableRealtimeTransactionIntegrationTest {
    @Autowired AreaService areaService;
    @Autowired TableService tableService;
    @Autowired AreaRepository areas;
    @Autowired DiningTableRepository tables;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean SimpMessagingTemplate messaging;
    @MockitoBean StringRedisTemplate redis;
    private final UUID tenant=UUID.randomUUID(),branch=UUID.randomUUID();
    private UUID area,first,second;
    private TransactionTemplate tx;
    private String topic;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void fixture() {
        TenantContextHolder.setTenantId(tenant);TenantContextHolder.setBranchId(branch);
        ValueOperations<String,String> values=mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        area=areas.saveAndFlush(Area.builder().tenantId(tenant).branchId(branch).areaCode("A").areaName("A").build()).getId();
        var persisted=areas.findById(area).orElseThrow();
        first=tables.saveAndFlush(DiningTable.builder().tenantId(tenant).branchId(branch).area(persisted).tableCode("T1").tableName("Before1").build()).getId();
        second=tables.saveAndFlush(DiningTable.builder().tenantId(tenant).branchId(branch).area(persisted).tableCode("T2").tableName("Before2").build()).getId();
        tx=new TransactionTemplate(transactions);
        topic="/topic/tenants/"+tenant+"/branches/"+branch+"/tables";
        clearInvocations(messaging);
    }
    @AfterEach void cleanup() {TenantContextHolder.clear();}
    private void rename(UUID id,String name) {
        tableService.updateTable(id,new UpdateTableRequest(null,name,null,null,null,null),branch);
    }
    private String name(UUID id) {return jdbc.queryForObject("select table_name from tables where id=?",String.class,id);}

    @Test void areaRollbackDoesNotPublishUncommittedTableChanges() {
        tx.executeWithoutResult(status->{areaService.deleteArea(area,branch);status.setRollbackOnly();});
        assertThat(areas.findById(area).orElseThrow().isActive()).isTrue();
        assertThat(tables.findById(first).orElseThrow().isActive()).isTrue();
        assertThat(tables.findById(second).orElseThrow().isActive()).isTrue();
        verifyNoInteractions(messaging);
    }
    @Test void committedAreaDeletionPublishesOnlyAfterDatabaseCommit() {
        tx.executeWithoutResult(status->{areaService.deleteArea(area,branch);verifyNoInteractions(messaging);});
        assertThat(areas.findById(area).orElseThrow().isActive()).isFalse();
        assertThat(tables.findById(first).orElseThrow().isActive()).isFalse();
        verify(messaging,times(2)).convertAndSend(eq(topic),any(Object.class));
    }
    @Test void outerFailureRollsBackActualTableMutationWithoutNotification() {
        assertThatThrownBy(()->tx.executeWithoutResult(status->{rename(first,"NotCommitted");throw new IllegalStateException("qa outer failure");}))
                .isInstanceOf(IllegalStateException.class).hasMessage("qa outer failure");
        assertThat(name(first)).isEqualTo("Before1");verifyNoInteractions(messaging);
    }
    @Test void actualSqlConstraintFailureAfterServiceMutationRollsBackWithoutNotification() {
        assertThatThrownBy(()->tx.executeWithoutResult(status->{
            rename(first,"NotCommitted");
            jdbc.update("update tables set table_name=null where id=?",first);
        })).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(name(first)).isEqualTo("Before1");verifyNoInteractions(messaging);
    }
    @Test void failureDuringCommitPreparationDiscardsQueuedMessage() {
        assertThatThrownBy(()->tx.executeWithoutResult(status->{
            rename(first,"NotCommitted");
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {throw new IllegalStateException("qa commit preparation failed");}
            });
        })).isInstanceOf(IllegalStateException.class);
        assertThat(name(first)).isEqualTo("Before1");verifyNoInteractions(messaging);
    }
    @Test void repeatedUpdatesRetainDistinctSnapshotsAndOriginalScopeUntilCommit() {
        tx.executeWithoutResult(status->{
            rename(first,"Snapshot1");rename(first,"Snapshot2");verifyNoInteractions(messaging);
            // Deferred dispatch must not derive its destination from the later thread context.
            TenantContextHolder.setBranchId(UUID.randomUUID());
        });
        TenantContextHolder.setBranchId(branch);
        assertThat(name(first)).isEqualTo("Snapshot2");
        var captured=ArgumentCaptor.forClass(Object.class);
        verify(messaging,times(2)).convertAndSend(eq(topic),captured.capture());
        var events=captured.getAllValues().stream().map(TableStatusChangedMessage.class::cast).toList();
        assertThat(events.stream().map(e->e.data().tableName())).containsExactly("Snapshot1","Snapshot2");
        assertThat(events).allSatisfy(e->{assertThat(e.tenantId()).isEqualTo(tenant);assertThat(e.branchId()).isEqualTo(branch);});
    }
    @Test void requiresNewCommitPublishesIndependentlyOfOuterRollback() {
        var inner=new TransactionTemplate(transactions);inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(status->{
            rename(first,"OuterRollback");
            inner.executeWithoutResult(nested->rename(second,"InnerCommitted"));
            verify(messaging).convertAndSend(eq(topic),any(Object.class));
            status.setRollbackOnly();
        });
        assertThat(name(first)).isEqualTo("Before1");assertThat(name(second)).isEqualTo("InnerCommitted");
        var captured=ArgumentCaptor.forClass(Object.class);verify(messaging).convertAndSend(eq(topic),captured.capture());
        assertThat(((TableStatusChangedMessage)captured.getValue()).data().id()).isEqualTo(second);
    }
    @Test void transportFailureAfterCommitDoesNotUndoDataOrEscapeToCaller() {
        doAnswer(invocation->{assertThat(name(first)).isEqualTo("Committed");throw new IllegalStateException("qa broker failure");})
                .when(messaging).convertAndSend(eq(topic),any(Object.class));
        tx.executeWithoutResult(status->rename(first,"Committed"));
        assertThat(name(first)).isEqualTo("Committed");verify(messaging).convertAndSend(eq(topic),any(Object.class));
    }
}
