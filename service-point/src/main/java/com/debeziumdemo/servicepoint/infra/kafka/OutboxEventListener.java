package com.debeziumdemo.servicepoint.infra.kafka;

import com.debeziumdemo.servicepoint.service.PointService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

/** 訂閱訂單服務經 Debezium 送出的 outbox 事件，只負責解析，處理邏輯在 PointService */
@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxEventListener {
    private final PointService pointService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @KafkaListener(topics = "db_order.ORDER", groupId = "point-service")
    public void handleOrderCreated(
            @Payload String payload,
            @Header("eventType") String eventType,
            @Header("eventId") String eventId,
            @Header(KafkaHeaders.RECEIVED_TOPIC) String topic
    ) throws Exception {
        log.info("收到事件：[{}] eventId={}，來自 topic：[{}]", eventType, eventId, topic);

        if (!"ORDER_CREATED".equals(eventType)) return;

        // JsonConverter 開啟 schema 時，事件本體在 payload 欄位
        JsonNode event = objectMapper.readTree(payload).get("payload");
        pointService.applyOrderCreated(
                eventId, event.get("orderId").asLong(), event.get("totalAmount").asInt());
    }
}
