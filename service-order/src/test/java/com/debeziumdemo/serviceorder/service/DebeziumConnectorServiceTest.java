package com.debeziumdemo.serviceorder.service;

import com.debeziumdemo.serviceorder.config.DebeziumConnectorProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DebeziumConnectorServiceTest {

    private static DebeziumConnectorProperties props() {
        var p = new DebeziumConnectorProperties();
        p.setName("order-connector");
        p.setConnectorClass("io.debezium.connector.mysql.MySqlConnector");
        p.setTopicPrefix("db_order");
        p.setDatabase(new DebeziumConnectorProperties.DatabaseConfig());
        p.setTable(new DebeziumConnectorProperties.TableConfig());
        p.getTable().setIncludeList("db_order.outbox_event");
        p.setConfigTopics(new DebeziumConnectorProperties.ConfigTopics());
        p.setSchemaHistory(new DebeziumConnectorProperties.SchemaHistoryConfig());
        return p;
    }

    private final Map<String, Object> config =
            new DebeziumConnectorService(new RestTemplate(), props()).buildConnectorConfig();

    @Test
    @DisplayName("只監聽 outbox_event，並用 Outbox Event Router 依 aggregatetype 分 topic")
    void routesOutboxByAggregateType() {
        assertThat(config)
                .containsEntry("table.include.list", "db_order.outbox_event")
                .containsEntry("transforms.outbox.type", "io.debezium.transforms.outbox.EventRouter")
                .containsEntry("transforms.outbox.route.by.field", "aggregatetype")
                .containsEntry("transforms.outbox.route.topic.replacement", "db_order.${routedByValue}");
    }

    @Test
    @DisplayName("事件類型與 outbox id 都放進 header，消費端靠 eventId 做冪等")
    void placesEventTypeAndIdInHeaders() {
        assertThat((String) config.get("transforms.outbox.table.fields.additional.placement"))
                .contains("eventtype:header:eventType")
                .contains("id:header:eventId");
    }
}
