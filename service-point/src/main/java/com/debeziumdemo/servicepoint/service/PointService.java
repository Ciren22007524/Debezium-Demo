package com.debeziumdemo.servicepoint.service;

import com.debeziumdemo.servicepoint.domain.model.PointTransaction;
import com.debeziumdemo.servicepoint.domain.model.ProcessedEvent;
import com.debeziumdemo.servicepoint.domain.model.TransactionType;
import com.debeziumdemo.servicepoint.domain.repository.PointTransactionRepository;
import com.debeziumdemo.servicepoint.domain.repository.ProcessedEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@Slf4j
@RequiredArgsConstructor
public class PointService {
    static final String ORDER_CREATED = "ORDER_CREATED";
    /** 每消費多少元回饋 1 點 */
    static final int AMOUNT_PER_POINT = 10;

    private final PointTransactionRepository pointTransactionRepository;
    private final ProcessedEventRepository processedEventRepository;

    /**
     * 處理 ORDER_CREATED：發回饋點數與「事件已處理」紀錄在同一個交易，重複送達的事件直接略過。
     *
     * @return 這次有實際發點數回傳 true；重複事件回傳 false
     */
    @Transactional
    public boolean applyOrderCreated(String eventId, Long orderId, int totalAmount) {
        if (processedEventRepository.existsById(eventId)) {
            log.info("略過重複事件：eventId={}", eventId);
            return false;
        }

        int earnedPoints = totalAmount / AMOUNT_PER_POINT;
        addEarnPoints(orderId, earnedPoints, "購物回饋");
        processedEventRepository.save(ProcessedEvent.builder()
                .eventId(eventId)
                .eventType(ORDER_CREATED)
                .build());
        log.info("儲值點數完成：orderId={}, points={}", orderId, earnedPoints);
        return true;
    }

    public void addEarnPoints(Long orderId, int points, String description) {
        PointTransaction transaction = PointTransaction.builder()
                .orderId(orderId)
                .type(TransactionType.EARN)
                .points(points)
                .description(description)
                .createdAt(LocalDateTime.now())
                .build();
        pointTransactionRepository.save(transaction);
    }

    public void addRedeemPoints(Long orderId, int points, String description) {
        PointTransaction transaction = PointTransaction.builder()
                .orderId(orderId)
                .type(TransactionType.REDEEM)
                .points(points)
                .description(description)
                .createdAt(LocalDateTime.now())
                .build();
        pointTransactionRepository.save(transaction);
    }

    public List<PointTransaction> getPointsByOrder(Long orderId) {
        return pointTransactionRepository.findAllByOrderId(orderId);
    }

    public List<PointTransaction> getAllPointsTransaction() {
        return pointTransactionRepository.findAll();
    }
}
