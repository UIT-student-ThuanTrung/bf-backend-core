package com.bf.table.service;

import com.bf.table.dto.event.TableLockEvent;
import com.bf.table.dto.event.TableStatusChangedMessage;
import com.bf.table.dto.event.TableUnlockEvent;
import com.bf.table.entity.DiningTable;
import com.bf.table.entity.enums.TableStatus;
import com.bf.table.mapper.TableMapper;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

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
}
