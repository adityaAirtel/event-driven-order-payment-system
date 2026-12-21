# Event-Driven Order & Payment Processing System

A production-style **Java 21 / Spring Boot 3.4** multi-module microservices backend demonstrating **Event-Driven Architecture**, **Choreography-based Saga Rollbacks**, **Redis Idempotency**, **Transactional Outbox**, **Optimistic Locking**, and **Kafka Dead Letter Topics (DLT)**.

---

## Architecture

```mermaid
flowchart LR
    Client["Client / Swagger / Postman"] -->|POST /api/orders + Idempotency-Key| OrderSvc["order-service (:8081)"]
    Client -->|GET/POST/PATCH /api/products| InvSvc["inventory-service (:8082)"]
    Client -->|GET /api/payments| PaySvc["payment-service (:8083)"]
    Client -->|GET /api/notifications| NotifSvc["notification-service (:8084)"]

    OrderSvc --> OrderDB[("order_db")]
    InvSvc --> InvDB[("inventory_db")]
    PaySvc --> PayDB[("payment_db")]
    NotifSvc --> NotifDB[("notification_db")]

    OrderSvc <--> Redis[("Redis (:6379)")]
    InvSvc <--> Redis
    PaySvc <--> Redis

    OrderSvc -->|OutboxPublisher| OrdersTopic["Kafka: orders.created"]
    OrdersTopic --> InvSvc
    InvSvc --> InvTopic["Kafka: inventory.events"]
    InvTopic --> PaySvc
    InvTopic --> OrderSvc
    InvTopic --> NotifSvc

    PaySvc --> PayTopic["Kafka: payment.events"]
    PayTopic --> OrderSvc
    PayTopic --> InvSvc
    PayTopic --> NotifSvc

    NotifSvc -.->|"@RetryableTopic (3 attempts)"| DLT["*.DLT (Dead Letter Topics)"]
```

---

## Saga Flow (Happy Path & Automatic Compensation)

```mermaid
sequenceDiagram
    participant C as Client
    participant O as order-service
    participant R as Redis
    participant K as Kafka
    participant I as inventory-service
    participant P as payment-service
    participant N as notification-service

    C->>O: POST /api/orders (Idempotency-Key)
    O->>R: SETNX idempotency:order:{key} (24h TTL)
    O->>O: Save Order (PENDING) + OutboxEvent in 1 DB tx
    O-->>C: 201 Created (PENDING)

    O->>K: OutboxPublisher -> orders.created
    K->>I: OrderCreatedEvent
    I->>I: Reserve stock (@Version optimistic lock)
    I->>K: InventoryReservedEvent -> inventory.events

    K->>P: InventoryReservedEvent
    P->>R: SETNX idempotency:payment:{key} (24h TTL)
    alt Payment Succeeds (amount <= 5000)
        P->>K: PaymentSucceededEvent -> payment.events
        K->>O: Mark Order CONFIRMED
        K->>I: Confirm reservation (deduct reservedStock)
        K->>N: Log ORDER_CONFIRMED notification
    else Payment Fails (amount > 5000 or key contains "fail")
        P->>K: PaymentFailedEvent -> payment.events
        K->>O: Mark Order CANCELLED
        K->>I: Release reservedStock back to availableStock
        K->>N: Log ORDER_CANCELLED_PAYMENT_FAILED notification
    end
```

---

## Key Engineering Features
- **Double-Layer Idempotency:** Redis `SETNX` (`24h TTL`) with SHA-256 request payload hashing (`201` on create, `200` replay with `X-Idempotency-Replayed: true`, `422` on payload mismatch, `409` on concurrent in-flight request) backed by PostgreSQL `UNIQUE` constraints.
- **Transactional Outbox Pattern:** `orders` and `outbox_events` are saved atomically in a single DB transaction; `OutboxPublisher` polls and sends to Kafka with broker ACK confirmation.
- **Concurrency / Zero Overselling:** JPA Optimistic Locking (`@Version`) with isolated `TransactionTemplate` retries prevents negative stock under parallel flash-sale load.
- **Choreography-based Saga Rollback:** Automatic compensating transaction returns reserved stock to `available_stock` when payment fails.
- **Redis Product Caching:** `@Cacheable` JSON cache (`10 min TTL`) on product reads with automatic `@CacheEvict` on stock updates and Kafka reservations.
- **Fault Tolerance:** Spring Kafka `@RetryableTopic` (3 attempts, exponential backoff `1s -> 2s`) with automatic `.DLT` Dead Letter Topics and `@DltHandler`.
- **Database-per-Service Isolation:** 4 isolated PostgreSQL databases (`order_db`, `inventory_db`, `payment_db`, `notification_db`).
- **RFC 7807 Error Handling:** Consistent `ProblemDetail` JSON responses via `@RestControllerAdvice`.

---

## Modules, Ports & Swagger UI

| Module | Port | Database | Swagger UI |
| :--- | :--- | :--- | :--- |
| `common-events` | - | - | Shared Java 21 event records & topic constants |
| `order-service` | `8081` | `order_db` | `http://localhost:8081/swagger-ui.html` |
| `inventory-service` | `8082` | `inventory_db` | `http://localhost:8082/swagger-ui.html` |
| `payment-service` | `8083` | `payment_db` | `http://localhost:8083/swagger-ui.html` |
| `notification-service` | `8084` | `notification_db` | `http://localhost:8084/swagger-ui.html` |
| **Kafka UI** | `8090` | - | `http://localhost:8090` |

> **Note:** Docker PostgreSQL is mapped to host port **`5433`** (`5433:5432`) so it does not collide with any local Windows PostgreSQL running on `5432`.

---

## Kafka Topics & Redis Keys

### Kafka Topics
| Topic | Events |
| :--- | :--- |
| `orders.created` | `OrderCreatedEvent` |
| `inventory.events` | `InventoryReservedEvent`, `InventoryReservationFailedEvent` |
| `inventory.events-retry-1000`, `-retry-2000`, `inventory.events.DLT` | Notification retry & dead-letter topics |
| `payment.events` | `PaymentSucceededEvent`, `PaymentFailedEvent` |
| `payment.events-retry-1000`, `-retry-2000`, `payment.events.DLT` | Notification retry & dead-letter topics |

### Redis Keys
| Pattern | Purpose | TTL |
| :--- | :--- | :--- |
| `products::{productId}` | JSON-cached product catalog read | `10 min` |
| `idempotency:order:{key}` | Order request hash + cached response | `24 hours` |
| `idempotency:payment:{key}` | Payment execution guard | `24 hours` |

---

## Quick Start

### Prerequisites
- Java 21 (JDK)
- Docker Desktop (WSL 2 enabled on Windows)
- Maven Wrapper (`mvnw.cmd` / `mvnw`) is already included — no global Maven installation required.

### 1. Start Infrastructure
```powershell
docker compose up -d
docker compose ps
```

### 2. Run Tests & Install Shared Module
```powershell
.\mvnw.cmd test
.\mvnw.cmd install -N
.\mvnw.cmd -pl common-events install -DskipTests
```

### 3. Run All 4 Services (in 4 separate terminals)
```powershell
.\mvnw.cmd -pl inventory-service spring-boot:run
.\mvnw.cmd -pl order-service spring-boot:run
.\mvnw.cmd -pl payment-service spring-boot:run
.\mvnw.cmd -pl notification-service spring-boot:run
```

### 4. Run the Concurrency Overselling Test
Creates a flash-sale item with `availableStock = 1` and fires 10 simultaneous orders:
```powershell
.\scripts\test-concurrency.ps1 -ConcurrentOrders 10
```

Import [order-payment-system.postman_collection.json](postman/order-payment-system.postman_collection.json) into Postman for ready-made API requests.

---

## Verified Results
- **Unit Test Suite (`.\mvnw.cmd test`):** `26/26` tests passing across `order-service` (`10`), `inventory-service` (`6`), `payment-service` (`5`), and `notification-service` (`5`).
- **Live Concurrency Stress Test (`10` parallel orders for `1` item):**
  - `CONFIRMED`: `1`, `SUCCEEDED Payments`: `1`, `ORDER_CONFIRMED Notif`: `1`
  - `CANCELLED`: `9`, `OUT_OF_STOCK Notifs`: `9`
  - `PENDING`: `0`
  - Final `availableStock`: `0`, `reservedStock`: `0` (zero overselling!)
- **Live Saga Rollback Test (`$5995.00 > $5000.00` limit):**
  - Payment declined -> Order `CANCELLED` -> Inventory reservation `RELEASED` (all 5 units returned to `availableStock`).
- **Live Idempotency Test:**
  - First request: `201 Created` (`X-Idempotency-Replayed: false`)
  - Replay with same key & body: `200 OK` (`X-Idempotency-Replayed: true`, same `orderId`)
  - Same key with modified body: `422 Unprocessable Entity`

---

## 3-Minute Internship Demo Script
1. Open **Kafka UI** (`http://localhost:8090`) to show topics (`orders.created`, `inventory.events`, `payment.events`, and `*.DLT`).
2. Call `GET http://localhost:8082/api/products` and pick a product ID.
3. Send `POST http://localhost:8081/api/orders` with `Idempotency-Key: demo-1` -> show `201 Created`. Re-send immediately -> show `200 OK` (`X-Idempotency-Replayed: true`, same `orderId`).
4. Send a high-value order (`> $5000` or key containing `fail`) -> show Order becomes `CANCELLED`, Payment `FAILED`, and Inventory stock returns automatically.
5. Run `.\scripts\test-concurrency.ps1` -> prove `1 CONFIRMED`, `9 CANCELLED`, `0` stock left!
6. Show `GET http://localhost:8084/api/notifications` for the complete notification audit trail.

---

## Resume Bullet Points
- Built an event-driven Order & Payment Processing microservices system using **Java 21, Spring Boot 3.4, Apache Kafka, PostgreSQL, and Redis**.
- Prevented duplicate orders/charges and flash-sale overselling using **Redis `SETNX` idempotency keys** (with SHA-256 payload verification), DB unique constraints, and **JPA Optimistic Locking (`@Version`)**.
- Implemented the **Transactional Outbox Pattern** and **Choreography-based Saga** with automatic stock rollback and **Kafka `@RetryableTopic` + Dead Letter Topics (`.DLT`)**.
- Verified zero overselling under parallel load via an automated concurrency test (`10` concurrent requests for `1` item -> `1 CONFIRMED`, `9 CANCELLED`, `0` remaining stock).
