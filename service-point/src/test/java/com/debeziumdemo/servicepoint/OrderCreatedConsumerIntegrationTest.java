package com.debeziumdemo.servicepoint;

import com.debeziumdemo.servicepoint.domain.model.PointTransaction;
import com.debeziumdemo.servicepoint.domain.repository.PointTransactionRepository;
import com.debeziumdemo.servicepoint.domain.repository.ProcessedEventRepository;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** 用真的 MySQL 與 Kafka 驗證：同一個 ORDER_CREATED 事件送兩次，點數只發一次。 */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class OrderCreatedConsumerIntegrationTest {

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0.34").withDatabaseName("db_point");

    @Container
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:3.8.1");

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;
    @Autowired
    PointTransactionRepository transactions;
    @Autowired
    ProcessedEventRepository processedEvents;

    private void sendOrderCreated(String eventId, long orderId, int totalAmount) throws Exception {
        String value = """
                {"schema":{"type":"struct"},"payload":{"orderId":%d,"totalAmount":%d,"items":[]}}"""
                .formatted(orderId, totalAmount);
        var record = new ProducerRecord<>("db_order.ORDER", "order", value);
        record.headers().add("eventType", "ORDER_CREATED".getBytes(StandardCharsets.UTF_8));
        record.headers().add("eventId", eventId.getBytes(StandardCharsets.UTF_8));
        kafkaTemplate.send(record).get();
    }

    @Test
    @DisplayName("重複送達的事件只發一次點數")
    void duplicateEventEarnsPointsOnce() throws Exception {
        sendOrderCreated("2001", 501L, 100);
        sendOrderCreated("2001", 501L, 100); // 模擬 Kafka 重送
        sendOrderCreated("2002", 502L, 250); // 最後一個不同事件：處理完代表前兩個也處理完了

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(processedEvents.count()).isEqualTo(2));
        assertThat(transactions.findAll())
                .extracting(PointTransaction::getOrderId, PointTransaction::getPoints)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(501L, 10),
                        org.assertj.core.groups.Tuple.tuple(502L, 25));
    }
}
