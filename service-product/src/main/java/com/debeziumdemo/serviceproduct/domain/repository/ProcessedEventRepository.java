package com.debeziumdemo.serviceproduct.domain.repository;

import com.debeziumdemo.serviceproduct.domain.model.ProcessedEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface ProcessedEventRepository extends JpaRepository<ProcessedEvent, String> {
}
