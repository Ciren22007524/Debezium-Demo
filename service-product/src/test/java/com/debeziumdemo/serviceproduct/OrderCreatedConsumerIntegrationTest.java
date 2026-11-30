package com.debeziumdemo.serviceproduct;

import com.debeziumdemo.serviceproduct.domain.repository.ProcessedEventRepository;
import com.debeziumdemo.serviceproduct.domain.repository.TestProductRepository;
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

/**
 * 用真的 MySQL 與 Kafka 驗證：同一個 ORDER_CREATED 事件送兩次，庫存只扣一次。
 * 事件格式與 Debezium Outbox Event Router 送出的一致（header 帶 eventType、eventId，本體包在 payload）。
 */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class OrderCreatedConsumerIntegrationTest {

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0.34").withDatabaseName("db_product");

    @Container
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:3.8.1");

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;
    @Autowired
    TestProductRepository products;
    @Autowired
    ProcessedEventRepository processedEvents;

    private void sendOrderCreated(String eventId, long productId, int quantity) throws Exception {
        String value = """
                {"schema":{"type":"struct"},"payload":{"orderId":%s,"totalAmount":0,
                 "items":[{"productId":%d,"quantity":%d}]}}""".formatted(eventId, productId, quantity);
        // 同一個 key 會進同一個 partition，確保三個事件依序處理
        var record = new ProducerRecord<>("db_order.ORDER", "order", value);
        record.headers().add("eventType", "ORDER_CREATED".getBytes(StandardCharsets.UTF_8));
        record.headers().add("eventId", eventId.getBytes(StandardCharsets.UTF_8));
        kafkaTemplate.send(record).get();
    }

    @Test
    @DisplayName("重複送達的事件只扣一次庫存")
    void duplicateEventDeductsStockOnce() throws Exception {
        int before = products.findById(1L).orElseThrow().getStock();

        sendOrderCreated("1001", 1L, 2);
        sendOrderCreated("1001", 1L, 2); // 模擬 Kafka 重送
        sendOrderCreated("1002", 1L, 1); // 最後一個不同事件：處理完代表前兩個也處理完了

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(processedEvents.count()).isEqualTo(2));
        assertThat(products.findById(1L).orElseThrow().getStock()).isEqualTo(before - 3);
    }
}
