# 🏗️ Tomato Architecture

> **One rule drives the design:** PostgreSQL decides who gets an order. Redis and Kafka only help it move fast.

[System](#diagram) · [Order journey](#order-journey) · [Data](#data-model) · [Concurrency](#concurrency) · [Trade-offs](#trade-offs)

## Diagram

```mermaid
flowchart LR
  C[Customer / Restaurant / Rider] -->|REST + JWT| API[Spring Boot API]
  P[Mock payment provider] -->|signed webhook| API
  API --> DB[(PostgreSQL)]
  API -->|location pings| R[(Redis)]
  API -->|order.ready| K[[Kafka]]
  K --> W[Dispatch worker]
  W --> R
  W --> DB
  R -->|pub/sub| SSE[SSE gateway]
  SSE -->|status, location, ETA| C
  API -->|tool calls| AI[Claude API]
```

The API, worker and SSE gateway are modules in one deployable.

## Order journey

```mermaid
sequenceDiagram
  actor C as Customer
  participant A as API
  participant K as Kafka
  participant W as Worker
  actor R as Rider
  C->>A: Create order
  Note over A: Payment webhook marks it paid
  Note over A: Restaurant sets ACCEPTED, then READY
  A->>K: order.ready
  K->>W: consume
  W->>R: offer (30 s), seen by polling
  R->>A: accept
  R->>A: location pings
  A-->>C: live location and ETA
```

## Data model

```mermaid
erDiagram
  users ||--o| riders : "is"
  users ||--o{ orders : "customer or restaurant"
  riders ||--o{ orders : "delivers"
  orders ||--o{ offers : "has"
  riders ||--o{ offers : "receives"
  orders ||--o{ order_events : "history"
  orders ||--o{ payment_events : "paid by"
  orders ||--o| idempotency_keys : "created with"
```

| Store | Holds |
|---|---|
| PostgreSQL | Users, riders, orders, offers, events, payments, idempotency keys |
| Redis | Rider positions (GEO), heartbeats, tracking cache, rate limits, pub/sub |
| Kafka | Topic `order.ready` |

## Order states

```mermaid
stateDiagram-v2
  [*] --> PLACED
  PLACED --> ACCEPTED: paid
  ACCEPTED --> READY
  READY --> PICKED_UP
  PICKED_UP --> DELIVERED
  PLACED --> CANCELLED
  ACCEPTED --> CANCELLED
  READY --> CANCELLED
```

Who may cancel depends on the role.

## Concurrency

1. Lock the order row, then the rider row.
2. Unique partial indexes: one pending and one accepted offer per order.
3. A pending offer reserves one unit of capacity.
4. `CHECK (load <= capacity)` in the database.
5. An accept after `expires_at` (database clock) returns 410.

## Trade-offs

| Choice | Gain | Cost |
|---|---|---|
| One deployable | Simple to run and deploy | API and worker scale together |
| Kafka for dispatch | Work happens outside the request | One more service to host |
| Scheduler re-publishes waiting orders | A lost message only delays an order | Polls the database every second |
| Locations only in Redis | No database write per ping | Positions are lost if Redis is wiped, until the next ping |
| SSE, not WebSocket | Simple, one direction is enough | Connections are held in app memory |
| Rule-based delay reasons | Same answer every time | Less nuanced than a model |
| Template fallback for support | Works without a model | No tool calls when no key is set |
