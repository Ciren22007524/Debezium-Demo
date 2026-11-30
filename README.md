# Debezium-Demo

用 **Transactional Outbox + Debezium CDC** 實作微服務之間的事件傳遞：下單後，訂單服務只寫自己的資料庫，商品服務扣庫存、點數服務發回饋點數都靠 Kafka 事件非同步完成，不需要分散式交易，也不會出現「DB 寫成功但訊息沒送出」的雙寫問題。

**技術棧**：Java 21 ・ Spring Boot 3.4 ・ Spring Cloud Gateway ・ Spring Kafka ・ Debezium 2.5（MySQL connector + Outbox Event Router）・ Kafka ・ MySQL 8 ・ Quasar（Vue 3 + TypeScript）・ Docker Compose ・ Gradle 多模組

## 為什麼用 Outbox + CDC

下單時最直覺的寫法是「存訂單，再發 Kafka 訊息」，但這兩步不在同一個交易裡：

| 情況 | 結果 |
| --- | --- |
| DB commit 成功，發訊息失敗 | 訂單存在，但庫存沒扣、點數沒發 |
| 先發訊息，DB rollback | 庫存被扣了，訂單卻不存在 |

這個專案的做法：

1. `service-order` 在**同一個 DB 交易**裡寫入 `test_order`、`order_item` 和 `outbox_event`，三者一起成功或一起失敗。
2. Debezium 讀 MySQL binlog，把 `outbox_event` 的新資料轉成 Kafka 事件。應用程式完全不直接呼叫 Kafka producer。
3. Debezium 的 **Outbox Event Router**（SMT）依 `aggregatetype` 決定 topic（`db_order.ORDER`），把 `eventtype` 放進 Kafka header，並展開 JSON payload。
4. `service-product`、`service-point` 各自用不同的 consumer group 訂閱同一個 topic，各做各的事。

## 架構

```mermaid
flowchart LR
  FE["前端<br/>Quasar :9000"] -->|/api/*| GW["service-gateway<br/>:8080"]
  GW -->|/orders/**| ORD["service-order<br/>:8081"]
  GW -->|/points/**| PT["service-point<br/>:8082"]
  GW -->|/products/**| PD["service-product<br/>:8083"]

  ORD -->|"同一個交易寫入<br/>order + outbox_event"| DBO[("MySQL<br/>db_order")]
  DBO -.->|binlog| DBZ["Debezium Connect<br/>Outbox Event Router"]
  DBZ -->|"topic: db_order.ORDER<br/>header: eventType"| K{{"Kafka"}}

  K -->|"group: product-service"| PD
  K -->|"group: point-service"| PT
  PD --> DBP[("db_product")]
  PT --> DBPT[("db_point")]
```

每個服務有自己的 database（`db_order`、`db_product`、`db_point`），服務之間不共用資料表。

## 下單流程

```mermaid
sequenceDiagram
  actor U as 使用者
  participant O as service-order
  participant DB as MySQL (db_order)
  participant D as Debezium
  participant K as Kafka
  participant P as service-product
  participant T as service-point

  U->>O: POST /orders（商品與數量）
  O->>DB: BEGIN
  O->>DB: INSERT test_order, order_item
  O->>DB: INSERT outbox_event（ORDER_CREATED）
  O->>DB: COMMIT
  O-->>U: 200 OK（不等下游）
  DB-->>D: binlog
  D->>K: db_order.ORDER（header eventType=ORDER_CREATED）
  par 各自消費
    K->>P: 扣庫存（State Pattern：SALE → SOLDOUT）
  and
    K->>T: 發回饋點數（訂單金額 ÷ 10）
  end
```

## 設計重點

| 項目 | 做法 | 位置 |
| --- | --- | --- |
| 原子寫入 | 訂單、明細、outbox 在同一個 `@Transactional` 內 | `service-order/.../service/OrderService.java` |
| Connector 自動註冊 | `service-order` 啟動時透過 Kafka Connect REST API 重新註冊 connector，設定集中在 `application.yml` | `DebeziumStartupRunner`、`DebeziumConnectorService` |
| 事件路由 | Outbox Event Router 依 `aggregatetype` 分 topic，`eventtype` 放 header，消費端不用解析 body 就能過濾 | `DebeziumConnectorService#setConnectorParams` |
| 一對多廣播 | 商品、點數服務使用不同 consumer group，各自收到完整事件 | `*/infra/kafka/OutboxEventListener.java` |
| 庫存狀態 | State Pattern：`SaleState` 扣庫存，歸零時轉為 `SOLDOUT`；`ProductStateFactory` 由 Spring 注入所有狀態 | `service-product/.../domain/state/` |
| Outbox 清理 | 排程每 10 分鐘標記 30 分鐘前的事件為已處理，每天 03:30 刪除 30 天前的資料，避免 outbox 無限成長 | `service-order/.../job/OutboxCleanupJob.java` |
| 單一入口 | Spring Cloud Gateway 依路徑轉發到各服務 | `service-gateway/src/main/resources/application.yml` |

## 本機執行

需要：Docker、JDK 21、Node.js 18 以上。

**1. 啟動基礎設施**（Kafka、Zookeeper、MySQL、Debezium Connect、Kafka UI）

```bash
docker compose up -d
```

MySQL 已開啟 `binlog-format=ROW`，啟動時 `init/init.sql` 會建立三個 database。

**2. 啟動四個服務**（各開一個終端機）

```bash
./gradlew :service-order:bootRun     # 8081，啟動時會自動註冊 Debezium connector
./gradlew :service-product:bootRun   # 8083，會建立範例商品
./gradlew :service-point:bootRun     # 8082
./gradlew :service-gateway:bootRun   # 8080
```

**3. 啟動前端**

```bash
cd frontend
npm install
npx quasar dev
```

開發伺服器會把 `/api/*` 轉給 gateway（`localhost:8080`）。

### 用 curl 試一次

```bash
# 查商品與庫存
curl localhost:8080/products

# 下單：商品 1 買 2 個
curl -X POST localhost:8080/orders \
  -H 'Content-Type: application/json' \
  -d '[{"productId":1,"quantity":2,"price":50}]'

# 幾秒後：庫存減少、點數多一筆
curl localhost:8080/products/1
curl localhost:8080/points
```

### 觀察事件

| 工具 | 網址 | 看什麼 |
| --- | --- | --- |
| Kafka UI | http://localhost:8088 | `db_order.ORDER` topic 的訊息與 `eventType` header |
| Kafka Connect REST | http://localhost:8183/connectors/order-connector/status | connector 是否為 `RUNNING` |

## 專案結構

```
service-gateway/    Spring Cloud Gateway，統一入口
service-order/      下單、寫 outbox、註冊 Debezium connector、outbox 清理排程
service-product/    商品查詢、消費 ORDER_CREATED 扣庫存（State Pattern）
service-point/      點數紀錄、消費 ORDER_CREATED 發回饋點數
frontend/           Quasar 前端：商品列表、下單、訂單與點數查詢
init/               MySQL 初始化 SQL
docker-compose.yml  Kafka、Zookeeper、MySQL、Debezium Connect、Kafka UI
```

## 已知限制與下一步

這是用來驗證 Outbox + CDC 流程的 demo，以下是正式環境還需要處理的地方：

- **消費端冪等**：Kafka 是 at-least-once，同一個事件可能送兩次。下一步是記錄已處理的 event id（或用 `orderId` 當唯一鍵），重複事件直接略過。
- **失敗補償**：庫存不足目前只記 log。正式做法是由商品服務發出 `STOCK_REJECTED` 事件，讓訂單服務把訂單改為取消（Saga）。
- **價格來源**：目前下單時的單價由前端傳入，正式環境應由商品服務提供。
- **Outbox 清理依據**：目前以「寫入超過 30 分鐘」視為已送出；可改為讀取 connector offset 再標記。
- **測試**：補上用 Testcontainers 跑 MySQL + Kafka 的整合測試。

## License

[MIT](LICENSE)
