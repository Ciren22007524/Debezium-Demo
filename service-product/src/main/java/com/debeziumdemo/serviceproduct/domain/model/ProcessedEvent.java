package com.debeziumdemo.serviceproduct.domain.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

/** 已處理過的事件：event_id 是主鍵，跟扣庫存寫在同一個交易，確保同一事件只生效一次 */
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Data
@Entity
@Table(name = "processed_event")
public class ProcessedEvent {

    @Id
    @Column(name = "event_id", length = 64)
    private String eventId;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @Column(name = "processed_at", nullable = false)
    private LocalDateTime processedAt;

    @PrePersist
    protected void onCreate() {
        if (processedAt == null) processedAt = LocalDateTime.now();
    }
}
