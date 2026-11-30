package com.debeziumdemo.serviceproduct.service;

import com.debeziumdemo.serviceproduct.domain.model.OrderLine;
import com.debeziumdemo.serviceproduct.domain.model.ProcessedEvent;
import com.debeziumdemo.serviceproduct.domain.model.ProductStatus;
import com.debeziumdemo.serviceproduct.domain.model.TestProduct;
import com.debeziumdemo.serviceproduct.domain.repository.ProcessedEventRepository;
import com.debeziumdemo.serviceproduct.domain.repository.TestProductRepository;
import com.debeziumdemo.serviceproduct.domain.state.ProductStateFactory;
import jakarta.persistence.OptimisticLockException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ProductServiceTest {

    private final TestProductRepository productRepository = mock(TestProductRepository.class);
    private final ProcessedEventRepository processedEventRepository = mock(ProcessedEventRepository.class);
    private ProductService service;

    private final Map<Long, TestProduct> products = Map.of(
            1L, TestProduct.builder().id(1L).stock(10).status(ProductStatus.SALE).build(),
            2L, TestProduct.builder().id(2L).stock(1).status(ProductStatus.SALE).build(),
            3L, TestProduct.builder().id(3L).stock(0).status(ProductStatus.SOLDOUT).build());

    @BeforeEach
    void setUp() {
        // 用 Spring 註冊的同一組 State，確保測的是正式的狀態轉移規則
        var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext(
                "com.debeziumdemo.serviceproduct.domain.state");
        service = new ProductService(productRepository, processedEventRepository,
                context.getBean(ProductStateFactory.class));
        when(productRepository.findById(any())).thenAnswer(inv -> Optional.ofNullable(products.get(inv.<Long>getArgument(0))));
    }

    @Test
    @DisplayName("第一次收到事件：扣庫存並記錄 eventId")
    void appliesNewEvent() {
        boolean applied = service.applyOrderCreated("42", List.of(new OrderLine(1L, 3)));

        assertThat(applied).isTrue();
        assertThat(products.get(1L).getStock()).isEqualTo(7);
        ArgumentCaptor<ProcessedEvent> saved = ArgumentCaptor.forClass(ProcessedEvent.class);
        verify(processedEventRepository).save(saved.capture());
        assertThat(saved.getValue().getEventId()).isEqualTo("42");
    }

    @Test
    @DisplayName("重複事件：不扣庫存、不再記錄")
    void skipsDuplicateEvent() {
        when(processedEventRepository.existsById("42")).thenReturn(true);

        boolean applied = service.applyOrderCreated("42", List.of(new OrderLine(1L, 3)));

        assertThat(applied).isFalse();
        assertThat(products.get(1L).getStock()).isEqualTo(10);
        verify(productRepository, never()).save(any());
        verify(processedEventRepository, never()).save(any());
    }

    @Test
    @DisplayName("部分商品庫存不足或已售完：只略過那幾項，其他照扣，事件仍記錄為已處理")
    void skipsRejectedLinesOnly() {
        boolean applied = service.applyOrderCreated("43", List.of(
                new OrderLine(1L, 2), new OrderLine(2L, 5), new OrderLine(3L, 1), new OrderLine(99L, 1)));

        assertThat(applied).isTrue();
        assertThat(products.get(1L).getStock()).isEqualTo(8);
        assertThat(products.get(2L).getStock()).isEqualTo(1);
        verify(productRepository, times(1)).save(any());
        verify(processedEventRepository).save(any());
    }

    @Test
    @DisplayName("非業務錯誤（樂觀鎖衝突）：往外丟讓交易回滾，且不記錄 eventId，Kafka 重送時會整筆重做")
    void propagatesUnexpectedFailure() {
        when(productRepository.save(products.get(2L))).thenThrow(new OptimisticLockException("conflict"));

        assertThatThrownBy(() -> service.applyOrderCreated("44",
                List.of(new OrderLine(1L, 1), new OrderLine(2L, 1))))
                .isInstanceOf(OptimisticLockException.class);
        verify(processedEventRepository, never()).save(any());
    }
}
