package com.debeziumdemo.serviceorder;

import com.debeziumdemo.serviceorder.domain.model.OutboxEvent;
import com.debeziumdemo.serviceorder.domain.model.TestOrder;
import com.debeziumdemo.serviceorder.domain.model.dto.ProductOrderRequest;
import com.debeziumdemo.serviceorder.domain.repository.OrderItemRepository;
import com.debeziumdemo.serviceorder.domain.repository.OutboxEventRepository;
import com.debeziumdemo.serviceorder.domain.repository.TestOrderRepository;
import com.debeziumdemo.serviceorder.service.OrderService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * 端到端驗證 Transactional Outbox + Debezium CDC：
 * 下單只寫 MySQL，Debezium 從 binlog 讀出 outbox_event，經 Outbox Event Router 送到 Kafka。
 * 跑的是真的 MySQL、Kafka 與 Debezium Connect，connector 由服務啟動時自動註冊（與正式流程相同）。
 */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class OutboxCdcIntegrationTest {

    static final Network NETWORK = Network.newNetwork();

    @Container
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0.34")
            .withNetwork(NETWORK)
            .withNetworkAliases("mysql")
            .withDatabaseName("db_order")
            .withUsername("root")
            .withPassword("root")
            // Debezium 需要 ROW 格式的 binlog
            .withCommand("--server-id=1", "--log-bin=mysql-bin",
                    "--binlog-format=ROW", "--binlog-row-image=FULL");

    @Container
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:3.8.1")
            .withNetwork(NETWORK)
            .withNetworkAliases("kafka")
            // 給同一個 Docker 網路裡的 Debezium Connect 使用的 listener
            .withListener("kafka:19092");

    @Container
    static GenericContainer<?> connect = new GenericContainer<>("debezium/connect:2.5")
            .withNetwork(NETWORK)
            .withExposedPorts(8083)
            .withEnv(Map.of(
                    "BOOTSTRAP_SERVERS", "kafka:19092",
                    "GROUP_ID", "order-cdc-test",
                    "CONFIG_STORAGE_TOPIC", "connect-configs",
                    "OFFSET_STORAGE_TOPIC", "connect-offsets",
                    "STATUS_STORAGE_TOPIC", "connect-statuses"))
            .dependsOn(kafka, mysql)
            .waitingFor(Wait.forHttp("/connectors").forStatusCode(200)
                    .withStartupTimeout(Duration.ofMinutes(3)));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", mysql::getJdbcUrl);
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
        // connector 設定是給 Connect 容器用的，所以用 Docker 網路內的主機名稱
        registry.add("debezium.connector.endpoint-url",
                () -> "http://" + connect.getHost() + ":" + connect.getMappedPort(8083) + "/connectors");
        registry.add("debezium.connector.database.hostname", () -> "mysql");
        registry.add("debezium.connector.database.port", () -> "3306");
        registry.add("debezium.connector.kafka.bootstrap-servers", () -> "kafka:19092");
        registry.add("debezium.connector.schema-history.bootstrap-servers", () -> "kafka:19092");
    }

    @Autowired
    OrderService orderService;
    @Autowired
    TestOrderRepository orders;
    @Autowired
    OrderItemRepository orderItems;
    @Autowired
    OutboxEventRepository outboxEvents;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private static ProductOrderRequest line(long productId, int quantity, String price) {
        var req = new ProductOrderRequest();
        req.setProductId(productId);
        req.setQuantity(quantity);
        req.setPrice(price == null ? null : new BigDecimal(price));
        return req;
    }

    @Test
    @DisplayName("下單後，Debezium 把 outbox 事件送到 db_order.ORDER，header 帶 eventType 與 eventId")
    void orderCreatedReachesKafkaThroughCdc() throws Exception {
        orderService.createOrder(List.of(line(1L, 2, "50"), line(2L, 1, "200")));

        TestOrder order = orders.findAll().getFirst();
        OutboxEvent outbox = outboxEvents.findAll().getFirst();
        assertThat(order.getTotalAmount()).isEqualTo(300);
        assertThat(orderItems.findAllByOrderId(order.getId())).hasSize(2);

        ConsumerRecord<String, String> event = pollFirst("db_order.ORDER", Duration.ofMinutes(2));

        assertThat(header(event, "eventType")).isEqualTo("ORDER_CREATED");
        assertThat(header(event, "eventId")).isEqualTo(String.valueOf(outbox.getId()));
        JsonNode payload = objectMapper.readTree(event.value()).get("payload");
        assertThat(payload.get("orderId").asLong()).isEqualTo(order.getId());
        assertThat(payload.get("totalAmount").asInt()).isEqualTo(300);
        assertThat(payload.get("items")).hasSize(2);
    }

    private ConsumerRecord<String, String> pollFirst(String topic, Duration timeout) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "outbox-cdc-test",
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest",
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        List<ConsumerRecord<String, String>> received = new ArrayList<>();
        try (var consumer = new KafkaConsumer<String, String>(config)) {
            consumer.subscribe(List.of(topic));
            await().atMost(timeout).pollInterval(Duration.ofMillis(200)).until(() -> {
                consumer.poll(Duration.ofMillis(500)).forEach(received::add);
                return !received.isEmpty();
            });
        }
        return received.getFirst();
    }

    private static String header(ConsumerRecord<String, String> record, String key) {
        var h = record.headers().lastHeader(key);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }
}
