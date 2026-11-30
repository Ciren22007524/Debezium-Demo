package com.debeziumdemo.servicepoint.service;

import com.debeziumdemo.servicepoint.domain.model.PointTransaction;
import com.debeziumdemo.servicepoint.domain.model.TransactionType;
import com.debeziumdemo.servicepoint.domain.repository.PointTransactionRepository;
import com.debeziumdemo.servicepoint.domain.repository.ProcessedEventRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PointServiceTest {

    private final PointTransactionRepository transactions = mock(PointTransactionRepository.class);
    private final ProcessedEventRepository processedEvents = mock(ProcessedEventRepository.class);
    private final PointService service = new PointService(transactions, processedEvents);

    @Test
    @DisplayName("第一次收到事件：依訂單金額 ÷ 10 發點數並記錄 eventId")
    void earnsPointsOnce() {
        boolean applied = service.applyOrderCreated("7", 100L, 359);

        assertThat(applied).isTrue();
        ArgumentCaptor<PointTransaction> saved = ArgumentCaptor.forClass(PointTransaction.class);
        verify(transactions).save(saved.capture());
        assertThat(saved.getValue().getPoints()).isEqualTo(35);
        assertThat(saved.getValue().getType()).isEqualTo(TransactionType.EARN);
        assertThat(saved.getValue().getOrderId()).isEqualTo(100L);
        verify(processedEvents).save(any());
    }

    @Test
    @DisplayName("重複事件：不再發點數")
    void skipsDuplicateEvent() {
        when(processedEvents.existsById("7")).thenReturn(true);

        boolean applied = service.applyOrderCreated("7", 100L, 359);

        assertThat(applied).isFalse();
        verify(transactions, never()).save(any());
        verify(processedEvents, never()).save(any());
    }
}
