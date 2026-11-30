package com.debeziumdemo.serviceorder.service;

import com.debeziumdemo.serviceorder.config.DebeziumConnectorProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

@Service
@Slf4j
@RequiredArgsConstructor
public class DebeziumConnectorService {

    private final RestTemplate restTemplate;
    private final DebeziumConnectorProperties props;

    public void registerOutboxConnector() {
        // 刪除已有的connector
        deleteConnector();
        Map<String, Object> config = buildConnectorConfig();
        Map<String, Object> payload = new HashMap<>();
        payload.put("name", props.getName());
        payload.put("config", config);

        try {
            log.info("Debezium connector payload: {}", new ObjectMapper().writeValueAsString(payload));

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            HttpEntity<Map<String, Object>> request = new HttpEntity<>(payload, headers);

            ResponseEntity<String> response = restTemplate.postForEntity(props.getEndpointUrl(), request, String.class);
            log.info("Debezium connector register response; status: {}, body: {}", response.getStatusCode(), response.getBody());
        } catch (HttpClientErrorException.Conflict e) {
            log.warn("Connector already exists: {}", e.getMessage());
        } catch (Exception e) {
            log.error("Failed to register Debezium connector", e);
        }
    }

    private void deleteConnector() {
        String connectorUrl = props.getEndpointUrl() + "/" + props.getName();

        try {
            URL url = new URL(connectorUrl);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("DELETE");
            conn.setRequestProperty("Accept", "application/json");
            conn.setDoOutput(false);
            conn.connect();

            int responseCode = conn.getResponseCode();
            log.info("DELETE returned status: {}", responseCode);
        } catch (Exception e) {
            log.warn("Delete connector failed: {}", e.getMessage());
        }
    }

    /** 組出要送給 Kafka Connect REST API 的 connector 設定 */
    Map<String, Object> buildConnectorConfig() {
        Map<String, Object> config = new HashMap<>();
        config.put("connector.class", props.getConnectorClass());
        config.put("database.hostname", props.getDatabase().getHostname());
        config.put("topic.prefix", props.getTopicPrefix());
        config.put("database.port", props.getDatabase().getPort());
        config.put("database.user", props.getDatabase().getUser());
        config.put("database.password", props.getDatabase().getPassword());
        config.put("database.server.id", props.getDatabase().getServerId());
        config.put("database.server.name", props.getDatabase().getServerName());
        config.put("database.include.list", props.getDatabase().getIncludeList());
        config.put("table.include.list", props.getTable().getIncludeList());
        config.put("schema.history.internal.kafka.bootstrap.servers", props.getSchemaHistory().getBootstrapServers());
        config.put("schema.history.internal.kafka.topic", props.getSchemaHistory().getTopic());
        config.put("tombstones.on.delete", String.valueOf(props.isTombstonesOnDelete()));
        config.put("include.schema.changes", String.valueOf(props.isIncludeSchemaChanges()));
        config.put("config.storage.topic", props.getConfigTopics().getConfigStorageTopic());
        config.put("offset.storage.topic", props.getConfigTopics().getOffsetStorageTopic());
        config.put("status.storage.topic", props.getConfigTopics().getStatusStorageTopic());
        config.put("snapshot.mode", "initial");
        config.put("transforms", "outbox");
        config.put("transforms.outbox.type", "io.debezium.transforms.outbox.EventRouter");
        config.put("transforms.outbox.route.by.field", "aggregatetype");
        config.put("transforms.outbox.route.topic.replacement", props.getTopicPrefix() + ".${routedByValue}");
        // outbox 的 id 放進 header，消費端用它判斷事件是否處理過（Kafka 是 at-least-once，可能重送）。
        // 不直接用 Debezium 預設的 "id" header：Spring Messaging 會用自己產生的 UUID 蓋掉同名 header。
        config.put("transforms.outbox.table.fields.additional.placement",
                "eventtype:header:eventType,id:header:eventId");
        config.put("transforms.outbox.table.expand.json.payload", "true");
        return config;
    }
}
