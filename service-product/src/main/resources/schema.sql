CREATE TABLE IF NOT EXISTS test_product (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    version INT,
    `name` VARCHAR(255),
    description TEXT,
    price DECIMAL,
    stock INT,
    status VARCHAR(255),
    img_url VARCHAR(255),
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

-- 已處理過的事件 id：Kafka 是 at-least-once，同一個事件可能送兩次，用它讓扣庫存只做一次
CREATE TABLE IF NOT EXISTS processed_event (
    event_id VARCHAR(64) PRIMARY KEY,
    event_type VARCHAR(64) NOT NULL,
    processed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
