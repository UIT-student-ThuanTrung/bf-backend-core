package com.bf.table.service;

import com.bf.table.dto.event.TableLockEvent;
import com.bf.table.dto.event.TableStatusChangedMessage;
import com.bf.table.dto.event.TableUnlockEvent;
import com.bf.table.entity.DiningTable;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.entity.enums.TableStatus;
import com.bf.table.mapper.TableMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.any;

class TableRealtimePublisherTest {
    private final SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
    private final TableRealtimePublisher publisher = new TableRealtimePublisher(messaging);
    private final UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), tableId = UUID.randomUUID();
    private final String topic = "/topic/tenants/" + tenant + "/branches/" + branch + "/tables";

    @Test void statusTopicEnvelopeAndPayloadUseTheMappedEntityScope() {
        var entity = DiningTable.builder().id(tableId).tenantId(tenant).branchId(branch)
                .tableCode("T1").status(TableStatus.AVAILABLE).build();
        var response = Mappers.getMapper(TableMapper.class).toTableResponse(entity);
        publisher.broadcastTableChange(response);
        var payload = ArgumentCaptor.forClass(Object.class);
        verify(messaging).convertAndSend(eq(topic), payload.capture());
        var event = (TableStatusChangedMessage) payload.getValue();
        assertThat(event.tenantId()).isEqualTo(tenant);
        assertThat(event.branchId()).isEqualTo(branch);
        assertThat(event.data().tenantId()).isEqualTo(tenant);
        assertThat(event.data().branchId()).isEqualTo(branch);
    }

    @Test void missingScopeNeverProducesAnUnscopedTopic() {
        publisher.broadcastTableChange(null);
        var mapper = Mappers.getMapper(TableMapper.class);
        publisher.broadcastTableChange(mapper.toTableResponse(DiningTable.builder().branchId(branch).build()));
        publisher.broadcastTableChange(mapper.toTableResponse(DiningTable.builder().tenantId(tenant).build()));
        verifyNoInteractions(messaging);
    }

    @Test void lockAndUnlockPayloadsCarryTheTopicScope() {
        publisher.broadcastTableLocked(tenant, branch, tableId, "cashier");
        publisher.broadcastTableUnlocked(tenant, branch, tableId);
        var payload = ArgumentCaptor.forClass(Object.class);
        verify(messaging, times(2)).convertAndSend(eq(topic), payload.capture());
        var locked = (TableLockEvent) payload.getAllValues().get(0);
        var unlocked = (TableUnlockEvent) payload.getAllValues().get(1);
        assertThat(locked.tenantId()).isEqualTo(tenant);
        assertThat(locked.branchId()).isEqualTo(branch);
        assertThat(unlocked.tenantId()).isEqualTo(tenant);
        assertThat(unlocked.branchId()).isEqualTo(branch);
    }

    @AfterEach void cleanSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }
    private DiningTableResponse snapshot() {
        return Mappers.getMapper(TableMapper.class).toTableResponse(DiningTable.builder().id(tableId)
                .tenantId(tenant).branchId(branch).tableCode("T1").status(TableStatus.AVAILABLE).build());
    }
    private void beginSynchronization() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }
    @Test void statusWaitsForSuccessfulCommit() {
        beginSynchronization();publisher.broadcastTableChange(snapshot());verifyNoInteractions(messaging);
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(messaging).convertAndSend(eq(topic),any(Object.class));
    }
    @Test void rollbackCompletionNeverPublishesStatus() {
        beginSynchronization();publisher.broadcastTableChange(snapshot());
        TransactionSynchronizationManager.getSynchronizations().forEach(s->s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        verifyNoInteractions(messaging);
    }
    @Test void synchronizationWithoutActualTransactionKeepsImmediateBehavior() {
        TransactionSynchronizationManager.initSynchronization();publisher.broadcastTableChange(snapshot());
        verify(messaging).convertAndSend(eq(topic),any(Object.class));
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
    }
    @Test void actualTransactionWithoutSynchronizationDoesNotPublishEarly() {
        TransactionSynchronizationManager.setActualTransactionActive(true);publisher.broadcastTableChange(snapshot());
        verifyNoInteractions(messaging);
    }
    @Test void redisLockNotificationsStayImmediateDuringDatabaseRollback() {
        beginSynchronization();
        publisher.broadcastTableLocked(tenant,branch,tableId,"cashier");publisher.broadcastTableUnlocked(tenant,branch,tableId);
        verify(messaging,times(2)).convertAndSend(eq(topic),any(Object.class));
        TransactionSynchronizationManager.getSynchronizations().forEach(s->s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        verify(messaging,times(2)).convertAndSend(eq(topic),any(Object.class));
    }
    @Test void transportFailureAfterCommitDoesNotEscapeCallback() {
        doThrow(new IllegalStateException("qa broker unavailable")).when(messaging).convertAndSend(eq(topic),any(Object.class));
        beginSynchronization();publisher.broadcastTableChange(snapshot());
        assertThatCode(()->TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit))
                .doesNotThrowAnyException();
        verify(messaging).convertAndSend(eq(topic),any(Object.class));
    }
}
