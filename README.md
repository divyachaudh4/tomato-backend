<div align="center">

# 🍅 Tomato

### Real-time food dispatch backend

Order → Pay → Cook → Dispatch → Track → Deliver

[Java](https://img.shields.io/badge/Java-21-orange)
[Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1-6DB33F)
[PostgreSQL](https://img.shields.io/badge/PostgreSQL-truth-336791)
[Redis](https://img.shields.io/badge/Redis-GEO-DC382D)
[Kafka](https://img.shields.io/badge/Kafka-dispatch-231F20)

[**Live app**](<LIVE_URL>/app.html) · [**API docs**](<LIVE_URL>/docs) · [**Architecture**](ARCHITECTURE.md)

</div>

---

## 🏆 Load test

| Orders | Riders | Delivered | Double assignments | Peak rider load | Offer p95 |
|:---:|:---:|:---:|:---:|:---:|:---:|
| **300** | **100** | **300** | **0** | **2** | **1.19 s** |

<sub>Measured locally over 120 s with `scripts/simulate.py`, including ignored offers.</sub>

## ✨ Highlights

- 🔒 **Safe dispatch:** row locks, unique indexes and a database capacity check.
- ⏱️ **30-second offers:** an unanswered order moves to the next rider.
- 📍 **Live tracking:** rider location, status and ETA over SSE.
- 💳 **Signed payments:** HMAC verification with duplicate protection.
- 🤖 **AI support:** reads real order data through tools.
- 🚀 **Extras:** order batching, surge-aware search and rate limiting.

## ⚡ Quick start

```bash
cp .env.example .env          # fill in the values
docker compose up --build     # http://localhost:8080/docs
```

| Variable | Purpose |
|---|---|
| `DB_PASSWORD` | Database password |
| `JWT_SECRET` | 32+ random characters |
| `WEBHOOK_SECRET` | Payment signature secret |
| `EVAL_HOOKS` | Enables test hooks |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | Creates the admin |
| `ANTHROPIC_API_KEY` | Enables the AI model |

Running outside Compose also needs `DB_URL`, `DB_USER`, `REDIS_URL` and `KAFKA_BOOTSTRAP_SERVERS`.

## 🔑 Test logins

Create them once with `python scripts/seed.py <LIVE_URL>`, then call `POST /api/auth/login`.

| Role | Email | Password |
|---|---|---|
| 🧑 Customer | `customer@demo.tomato` | `DemoPass123` |
| 🍳 Restaurant | `restaurant@demo.tomato` | `DemoPass123` |
| 🛵 Rider | `rider@demo.tomato` | `DemoPass123` |

The admin comes from environment variables and is not stored in this repository.

## 🔌 API

| Method | Endpoint | Purpose |
|---|---|---|
| `POST` | `/api/orders` | Create order (`Idempotency-Key`) |
| `GET` | `/api/orders/{id}` | Order details |
| `POST` | `/api/orders/{id}/status` | Move order state |
| `GET` | `/api/orders/{id}/track` | Live SSE stream (`?token=` allowed) |
| `POST` | `/api/riders/{id}/location` | Location ping |
| `GET` | `/api/riders/{id}/offers` | Pending offers |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | Accept offer |
| `POST` | `/api/payments/webhook` | Signed payment event |
| `POST` | `/api/support/ask` | AI support |
| `POST` | `/api/eval/actors` | Test hook |

**Support tools:** `get_my_orders`, `get_order`

## 📋 Feature status

✅ run locally  🟡 built, not fully verified

| Feature | Status | Notes |
|---|:---:|---|
| M1 Auth, roles, errors | 🟡 | Implemented |
| M2 State machine, idempotency | ✅ | Order flow run; edge cases not yet confirmed |
| M3 Rider locations | 🟡 | Offline rule not separately tested |
| M4 Dispatch and concurrency | ✅ | Load tested |
| M5 Tracking and ETA | 🟡 | SSE stream not separately verified |
| M6 Payment webhook | 🟡 | Valid payments run; forged and replay not confirmed |
| M7 AI support | 🟡 | Template answers run; live model not tested |
| G1 Race tests | 🟡 | Written, not yet run |
| G2 Simulator | ✅ | 300 orders |
| Bonus features | 🟡 | Not separately tested |

## 🧠 AI usage log

| When | Tool | Used for | Developer's part |
|---|---|---|---|
| 25-26 Dec 2026 | Claude (Anthropic) | Architecture, schema, Java code, tests, Docker, simulator, Postman collection, demo pages, docs | Chose Java and Kafka, set up services, ran the app |
| 25-26 Dec 2026 | Claude (Anthropic) | Diagnosing errors | Shared logs, applied fixes |
| 25-26 Dec 2026 | Claude (Anthropic) | Python prototype (not submitted) | Chose to submit Java |
| Runtime | Claude API | `/api/support/ask`, when a key is set | - |

## ⚠️ Known limits

Item prices come from the client. A rider who goes silent after accepting keeps the order. No refunds.
ETA ignores traffic.
