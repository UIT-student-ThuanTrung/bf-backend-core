package com.bf.order.service;

import com.bf.order.context.OrderJobExecutor;
import com.bf.order.persistence.OrderTransactionExecutor;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderOutboxPollingTest {
    private final OrderTransactionExecutor transactions = mock(OrderTransactionExecutor.class);
    private final String branch = UUID.randomUUID() + ":" + UUID.randomUUID();
    private final OrderOutbox worker = new OrderOutbox(transactions, new OrderJobExecutor(branch),
            null, branch + ":" + UUID.randomUUID() + ":CASHIER", 8);

    private void ticks(int count) {
        for (int i = 0; i < count; i++) {
            worker.poll();
        }
    }

    @Test
    void defaultChecksEveryTick() {
        ticks(15);
        verify(transactions, times(15)).write(any());
        verify(transactions, never()).read(any());
    }

    @Test
    void idleQueueChecksAgainWithinFiveTicksAndResumesOnPendingWork() {
        worker.setIdleBackoff(true);
        when(transactions.read(any())).thenReturn(false, true);
        ticks(14);
        verify(transactions, times(9)).write(any());
        verify(transactions).read(any());
        ticks(2);
        verify(transactions, times(11)).write(any());
    }

    @Test
    void localEnqueueWakesNextTick() {
        worker.setIdleBackoff(true);
        when(transactions.read(any())).thenReturn(false);
        ticks(10);
        worker.signalActivity();
        ticks(1);
        verify(transactions, times(10)).write(any());
    }

    @Test
    void delayedRetriesKeepNormalCadence() {
        worker.setIdleBackoff(true);
        when(transactions.read(any())).thenReturn(true);
        ticks(20);
        verify(transactions, times(20)).write(any());
    }
}
