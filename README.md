# Debezium-Demo

[![CI](https://github.com/Ciren22007524/debezium-demo/actions/workflows/ci.yml/badge.svg)](https://github.com/Ciren22007524/debezium-demo/actions/workflows/ci.yml)

**事件驅動的微服務**：訂單、商品、點數三個服務各自擁有資料庫，彼此不直接呼叫，只透過 Kafka 事件溝通。

下單後，訂單服務只寫自己的資料庫；商品服務扣庫存、點數服務發回饋點數，都由事件非同步完成。用 **Transactional Outbox + Debezium CDC** 保證「資料庫有寫入，事件就一定會送出」，消費端再用**冪等處理**保證「事件送兩次也只生效一次」，不需要分散式交易。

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
5. Kafka 只保證**至少送達一次**，同一個事件可能被消費兩次。消費端把處理過的 `eventId` 記在自己的 `processed_event` 表，跟業務資料寫在同一個交易，重複的事件直接略過。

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
  par 各自消費（eventId 已處理過就略過）
    K->>P: 同一個交易：扣庫存＋記錄 eventId
  and
    K->>T: 同一個交易：發點數＋記錄 eventId
  end
```

## 重送與失敗怎麼處理

| 情況 | 處理方式 |
| --- | --- |
| 同一個事件送了兩次 | `processed_event` 已有這個 `eventId`，直接略過 |
| 某個商品庫存不足、已售完 | 業務規則拒絕，重送也不會成功，只略過該項目，其他商品照扣 |
| 非預期錯誤（例如兩筆訂單同時扣同一商品，樂觀鎖衝突） | 整張訂單的扣庫存一起回滾、不記錄 `eventId`，由 Kafka 重送整個事件重做 |

最後一種情況是刻意設計的：如果每個商品各自一個交易，A 扣成功、B 失敗後重送，A 會被扣兩次。整張訂單放在同一個交易，重送時才能安全地整筆重做。


## 設計重點

| 項目 | 做法 | 位置 |
| --- | --- | --- |
| 原子寫入 | 訂單、明細、outbox 在同一個 `@Transactional` 內 | `service-order/.../service/OrderService.java` |
| Connector 自動註冊 | `service-order` 啟動時透過 Kafka Connect REST API 重新註冊 connector，設定集中在 `application.yml` | `DebeziumStartupRunner`、`DebeziumConnectorService` |
| 事件路由 | Outbox Event Router 依 `aggregatetype` 分 topic，`eventtype` 與 outbox `id` 放進 header（`eventType`、`eventId`），消費端不用解析 body 就能過濾 | `DebeziumConnectorService#buildConnectorConfig` |
| 一對多廣播 | 商品、點數服務使用不同 consumer group，各自收到完整事件 | `*/infra/kafka/OutboxEventListener.java` |
| 冪等消費 | `processed_event` 以 `eventId` 為主鍵，跟業務資料同一個交易寫入 | `ProductService#applyOrderCreated`、`PointService#applyOrderCreated` |
| 樂觀鎖 | 商品有 `@Version`，同時扣同一商品時不會互相覆蓋 | `service-product/.../domain/model/TestProduct.java` |
| 庫存狀態 | State Pattern：`SaleState` 扣庫存，歸零時轉為 `SOLDOUT`；`ProductStateFactory` 由 Spring 注入所有狀態 | `service-product/.../domain/state/` |
| Outbox 清理 | 排程每 10 分鐘標記 30 分鐘前的事件為已處理，每天 03:30 刪除 30 天前的資料，避免 outbox 無限成長 | `service-order/.../job/OutboxCleanupJob.java` |
| 單一入口 | Spring Cloud Gateway 依路徑轉發到各服務 | `service-gateway/src/main/resources/application.yml` |

## 快速開始

只需要 [Docker](https://docs.docker.com/get-docker/)（Docker Desktop 或 Docker Engine + Compose v2），不用裝 JDK、Node.js。

```bash
git clone https://github.com/Ciren22007524/debezium-demo.git
cd debezium-demo
docker compose up -d --build
```

開 http://localhost:8080 。第一次要下載映像檔並編譯，約 5–10 分鐘；整套約需 3 GB 記憶體。

停止：`docker compose down`；連資料一起清掉：`docker compose down -v`。

### 用 curl 試一次

```bash
# 查商品與庫存
curl localhost:8080/api/products

# 下單：商品 1 買 2 個
curl -X POST localhost:8080/api/orders \
  -H 'Content-Type: application/json' \
  -d '[{"productId":1,"quantity":2,"price":50}]'

# 幾秒後：庫存減少、點數多一筆
curl localhost:8080/api/products/1
curl localhost:8080/api/points
```

### 觀察事件

| 工具 | 網址 | 看什麼 |
| --- | --- | --- |
| Kafka UI（唯讀） | http://localhost:8088 | `db_order.ORDER` topic 的訊息與 `eventType` header |
| Kafka Connect REST | http://localhost:8183/connectors/order-connector/status | connector 是否為 `RUNNING` |

### 開發模式（改程式時）

需要 JDK 21、Node.js 18 以上。只用 Docker 起基礎設施，服務在本機跑：

```bash
docker compose up -d zookeeper kafka mysql connect kafka-ui
./gradlew :service-order:bootRun     # 8081，啟動時會自動註冊 Debezium connector
./gradlew :service-product:bootRun   # 8083，會建立範例商品
./gradlew :service-point:bootRun     # 8082
./gradlew :service-gateway:bootRun   # 8080
cd frontend && npm install && npx quasar dev
```

## 部署到網路上

同一份 `docker-compose.yml`，依主機環境疊一個設定檔。主機需要約 4 GB 記憶體（例：Oracle Cloud 免費 ARM、Hetzner CX22、家裡常開的電腦）。

```bash
# 新主機先裝 Docker（Ubuntu / Debian）
./deploy/install-docker.sh

cp .env.example .env   # 填入設定，並改掉 MYSQL_ROOT_PASSWORD
./deploy/deploy.sh tunnel
```

| 方式 | 指令 | 需要 | 適合 |
| --- | --- | --- | --- |
| Cloudflare Tunnel | `./deploy/deploy.sh tunnel` | `.env` 的 `CLOUDFLARE_TUNNEL_TOKEN`；Public Hostname 的 Service 填 `http://web:80` | 家用電腦、沒有固定 IP、不想開防火牆 |
| 自己的網域 + HTTPS | `./deploy/deploy.sh caddy` | `.env` 的 `DOMAIN`，DNS 指到主機，開 80／443 | 有公開 IP 的 VPS |
| 只在本機 | `./deploy/deploy.sh local` | — | 內網展示 |

更新版本也是重跑同一個指令（會 `git pull` 再重建）。公開展示建議每天把資料重置一次：

```bash
crontab -e
# 加入：0 4 * * * /path/to/debezium-demo/deploy/reset-demo.sh >> /tmp/demo-reset.log 2>&1
```

對外只開放前端（含 `/api`）；MySQL、Kafka、Kafka UI 等連接埠只綁 `127.0.0.1`，Kafka UI 設為唯讀。

> Render、Fly.io、Cloudflare Containers 等 PaaS 一次只跑一個容器，記憶體也不夠 Kafka + MySQL + 四個 JVM，這個專案不適合。

## 測試

```bash
./gradlew test
```

| 測試 | 驗證什麼 |
| --- | --- |
| `OutboxCdcIntegrationTest` | 跑真的 MySQL、Kafka、Debezium Connect（Testcontainers）：服務啟動時註冊 connector，下單後事件出現在 `db_order.ORDER`，header 帶 `eventType`、`eventId` |
| 商品、點數的 `OrderCreatedConsumerIntegrationTest` | 同一個事件送兩次到真的 Kafka，庫存只扣一次、點數只發一次 |
| `ProductServiceTest`、`PointServiceTest` | 重複事件、部分商品被拒、樂觀鎖衝突時要整筆回滾 |
| `SaleStateTest`、`DebeziumConnectorServiceTest` | 庫存狀態轉移；connector 的路由與 header 設定 |

整合測試需要 Docker，沒有 Docker 時會自動略過；GitHub Actions 每個 PR 都會完整跑一次。

## 專案結構

```
service-gateway/    Spring Cloud Gateway，統一入口
service-order/      下單、寫 outbox、註冊 Debezium connector、outbox 清理排程
service-product/    商品查詢、消費 ORDER_CREATED 扣庫存（State Pattern）
service-point/      點數紀錄、消費 ORDER_CREATED 發回饋點數
frontend/           Quasar 前端：商品列表、下單、訂單與點數查詢
init/               MySQL 初始化 SQL
docker-compose.yml  一鍵啟動整套（基礎設施 + 服務 + 前端）
deploy/             部署設定：Cloudflare Tunnel、Caddy（自動 HTTPS）、主機安裝與重置腳本
```

## 已知限制與下一步

這是用來驗證 Outbox + CDC 流程的 demo，以下是正式環境還需要處理的地方：

- **失敗補償**：庫存不足目前只記 log。正式做法是由商品服務發出 `STOCK_REJECTED` 事件，讓訂單服務把訂單改為取消（Saga）。
- **價格來源**：目前下單時的單價由前端傳入，正式環境應由商品服務提供。
- **Outbox 清理依據**：目前以「寫入超過 30 分鐘」視為已送出；可改為讀取 connector offset 再標記。
- **Dead Letter Topic**：非預期錯誤目前由 Spring Kafka 預設重試 10 次後記 log 並跳過；正式環境應轉送到 DLT，方便事後查明與重放。
- **`processed_event` 清理**：紀錄會持續增加，可比照 outbox 加排程清掉超過保留期限的資料。

## License

[MIT](LICENSE)
