# Sova — Distributed Job Scheduler & Queue Console

[![CI](https://github.com/lithincg/sova/actions/workflows/ci.yml/badge.svg)](https://github.com/lithincg/sova/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-1C1917?style=flat-square)
![Spring Boot 3.4](https://img.shields.io/badge/Spring%20Boot-3.4-166534?style=flat-square)
![PostgreSQL 16 + pgvector](https://img.shields.io/badge/PostgreSQL_16-pgvector-0F766E?style=flat-square)
![Redis 7.2](https://img.shields.io/badge/Redis-7.2-C2410C?style=flat-square)
![Azure Container Apps](https://img.shields.io/badge/Azure-Container_Apps-0078D4?style=flat-square)
![React 18 + TypeScript](https://img.shields.io/badge/React%2018-TypeScript-1C1917?style=flat-square)

**Live Deployment:** https://sova.lithincg.in *(Azure Container Apps · Southeast Asia + Neon `pgvector` + Upstash Redis + Gemini AI)*

A distributed background job scheduler built with **Java 21, Spring Boot 3.4, PostgreSQL 16 (`pgvector`), Redis 7.2, Flyway, React 18, and Docker**. Multiple worker instances claim work concurrently without double-execution via PostgreSQL row locking (`FOR UPDATE SKIP LOCKED`), renew short-lived Redis heartbeats while executing, record per-attempt execution traces, recover crashed jobs automatically through a background reaper, cluster dead-letter failures with `pgvector` + AI triage, and expose queue operations over a Streamable HTTP **MCP (Model Context Protocol)** server.

![Sova Pipeline Board](docs/screenshots/pipeline-board.png)

---

## Verified Capabilities & Checks

Every core concurrency, durability, and retry invariant is enforced in PostgreSQL / domain constraints and backed by automated JUnit 5 + Testcontainers integration checks (`./mvnw verify`):

| Capability | Mechanism | Verification |
|---|---|---|
| **Race-free concurrent claiming** | Single atomic CTE `SELECT ... FOR UPDATE SKIP LOCKED` + `UPDATE ... RETURNING` backed by partial index `idx_jobs_claimable` (`WHERE status = 'PENDING'`) | `JobClaimingAndReaperIT.concurrentWorkers_claimEveryJobExactlyOnceWithoutDuplicates` — **8 parallel worker threads claiming 40 jobs**: verified `40` claimed and `40` unique IDs (**0 double-claims, 0 lost jobs**) |
| **Worker crash recovery (at-least-once)** | Redis TTL heartbeat keys (`sova:hb:<jobId>`, `30s` TTL refreshed every `10s`); `JobReaper` scans `idx_jobs_in_flight` every `15s` (after `15s` claim grace) | `JobClaimingAndReaperIT.reaper_requeuesCrashedJobWhenHeartbeatMissing` — verifies expired heartbeat requeues `PENDING`, clears `claimedBy`, increments attempts, and writes a `REAPED` audit row |
| **Attempt history & waterfall timing** | `V3__add_job_attempts.sql` (`job_attempts` indexed by `(job_id, id)`) tracks worker ID, outcome (`SUCCEEDED \| FAILED \| REAPED`), error, and `duration_ms` | `JobClaimingAndReaperIT.failureThenSuccess_recordsOrderedAttemptHistory` & `JobServiceTest` — verifies ordered `FAILED -> SUCCEEDED` attempt trace |
| **Guarded state machine & backoff** | `Job` entity enforces legal transitions (`PENDING -> CLAIMED -> RUNNING -> SUCCEEDED \| PENDING \| DEAD`), exponential backoff (`5s` base, `300s` cap + jitter), and manual DLQ replay | `JobStateMachineTest` (**4 unit tests**) — verifies illegal transition guards, `5 * 2^attempt + jitter` schedule calculation, crash requeue caps, and `DEAD -> PENDING` replay |
| **Idempotent enqueue** | Optional `Idempotency-Key` request header backed by unique partial index `idx_jobs_idempotency_key` (`WHERE idempotency_key IS NOT NULL`) | Tested via live Playground (`Idempotent submit` returning identical job UUID across parallel `POST /jobs` calls) and `JobService` conflict checks |
| **AI DLQ triage & `pgvector` clustering** | `V4__add_ai_triage.sql` (`dlq_clusters` with 768-dim HNSW cosine index `idx_dlq_clusters_embedding`); async `dlq_triage` worker embeds dead-letter traces (`gemini-embedding-001` or local fallback), groups matching failures via `<=>`, and classifies root cause + `safeToReplay` via structured JSON (`gemini-3.1-flash-lite-preview` or heuristic fallback) | `DlqTriageAndMcpIT.pgvectorClustering_groupsSimilarDeadJobsAndMcpReplaysCluster` & `AiGatewayClientTest` (**3 unit tests**) |
| **MCP server for ops** | Streamable HTTP JSON-RPC 2.0 endpoint at `POST /mcp` (`initialize`, `tools/list`, `tools/call`) exposing `get_queue_stats`, `list_dlq_clusters`, `get_job_attempts`, `triage_dead_job`, `replay_job`, and `replay_dlq_cluster` | `DlqTriageAndMcpIT` verifies `tools/list` and cluster replay via `tools/call` |
| **Graceful worker drain** | Spring Boot graceful shutdown (`20s` phase timeout) lets active executions release heartbeats cleanly before exit | Configured in `application.yml` (`server.shutdown: graceful`) |

---

## Pipeline Console

Sova ships a Vite + React 18 TypeScript UI bundled directly into the Spring Boot container via a multi-stage Docker build (`frontend/dist/` → `src/main/resources/static/`):

- **Swimlane Board (`#/jobs`):** Four real-time columns (**Queued**, **In Flight**, **Completed**, **Dead Letter**) with animated flight bars, segmented attempt meters, live backoff countdowns, `Clear done` toggle, and one-click single or batch **`Replay all`** for dead-letter jobs.
- **Execution Trace Drawer & Job Detail (`#/jobs/:id`):** Slide-over Vaul drawer and dedicated detail route rendering waterfall `<WaterfallTrace />` spans per attempt/backoff gap, worker IDs, error callouts, `cURL` generator, and raw JSON.
- **Interactive Playground (`#/playground`):** Six built-in API scenarios (*Concurrency burst*, *Retry with backoff*, *Dead letter + replay*, *Idempotent submit*, *Delayed job*, *Priority ordering*) showing raw `POST /jobs` payloads, dedupe banners, and clearable response logs.
- **Keyboard Navigation:** Press `Ctrl K` / `Cmd K` to open the command palette or `N` to open the Enqueue job drawer.

| Trace Waterfall Inspector | Live Idempotency Playground |
|---|---|
| ![Execution Trace Drawer](docs/screenshots/trace-drawer.png) | ![Playground Idempotency Check](docs/screenshots/playground.png) |

---

## REST API

| Method | Path | Description |
|---|---|---|
| `POST` | `/jobs` | Enqueue job (`type`: `echo \| sleep \| flaky`, `payload`, `priority`, `maxAttempts`, optional `scheduledAt`); supports `Idempotency-Key` |
| `GET` | `/jobs` | List the 200 most recent jobs (optional `?status=PENDING \| CLAIMED \| RUNNING \| SUCCEEDED \| DEAD`) |
| `GET` | `/jobs/stats` | Live job counts grouped by `JobStatus` |
| `GET` | `/jobs/{id}` | Fetch single job metadata and state |
| `GET` | `/jobs/{id}/attempts` | Fetch ordered execution attempts (`attemptNumber`, `workerId`, `outcome`, `error`, `startedAt`, `finishedAt`, `durationMs`) |
| `POST` | `/jobs/{id}/replay` | Reset a `DEAD` job back to `PENDING` with `attempts = 0` |
| `GET` | `/ai/clusters` | List `pgvector` DLQ failure clusters with AI root-cause diagnosis and `safeToReplay` flags |
| `POST` | `/ai/triage/{jobId}` | Run AI root-cause triage and `pgvector` clustering on a `DEAD` job |
| `POST` | `/ai/clusters/{clusterId}/replay` | Replay all active `DEAD` jobs belonging to a failure cluster |
| `POST` | `/mcp` | Streamable HTTP MCP server (JSON-RPC 2.0 tools for queue inspection, AI triage, and replay) |
| `GET` | `/health` | Plain status probe |
| `GET` | `/api/info` | Service metadata & endpoint summary |

---

## Observability & Metrics

Spring Boot Actuator exposes `/actuator/health`, `/actuator/info`, `/actuator/metrics`, and `/actuator/prometheus` (tagged with `application=sova`), plus structured MDC logging (`workerId`, `jobId`).

Sova emits the following application counters from `JobExecutionService`:

| Metric | Tags | Description |
|---|---|---|
| `sova.jobs.completed` | `status=succeeded` \| `status=dead` | Total terminal job outcomes recorded by workers |
| `sova.jobs.retried` | — | Transient execution failures rescheduled with exponential backoff |
| `sova.jobs.reclaimed` | — | Stale in-flight jobs reclaimed by `JobReaper` after missed Redis heartbeats |
| `sova.ai.clusters.created` / `matched` | — | New vs. semantically matched `pgvector` DLQ failure clusters |
| `sova.ai.triage.completed` | `category` | Completed AI/heuristic DLQ root-cause diagnoses |
| `sova.ai.clusters.replayed` | — | Jobs replayed in bulk from a DLQ failure cluster |

---

## Run Locally

### Full 2-Worker Stack (Docker Compose)
Starts PostgreSQL 16, Redis 7.2, and two independent worker instances (`worker-1` on `:8080`, `worker-2` on `:8081`):

```bash
docker compose up --build
```

- Console & API (Worker 1): `http://localhost:8080`
- Console & API (Worker 2): `http://localhost:8081`

### Quick `curl` Examples

```bash
# Submit an echo job
curl -X POST http://localhost:8080/jobs \
  -H "Content-Type: application/json" \
  -d '{"type":"echo","payload":"hello sova","priority":5}'

# Submit a flaky job (fails once, retries with backoff, succeeds on attempt 2)
curl -X POST http://localhost:8080/jobs \
  -H "Content-Type: application/json" \
  -d '{"type":"flaky","payload":"1","maxAttempts":3}'

# Idempotent submission (repeated calls return the exact same UUID)
curl -X POST http://localhost:8080/jobs \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: order-4821" \
  -d '{"type":"echo","payload":"charge customer"}'

# Inspect execution attempt trace or replay a dead job
curl -s http://localhost:8080/jobs/<job-uuid>/attempts
curl -X POST http://localhost:8080/jobs/<job-uuid>/replay
```

### Frontend Development

```bash
cd frontend
npm install
npm run dev    # Proxies /jobs, /ai, /mcp, /actuator, /health, /api -> http://localhost:8080
npm run build  # Type-check (tsc -b) + Vite production bundle
```

---

## Tests

```bash
# Fast unit suite (no Docker required)
./mvnw test

# Full unit + Testcontainers PostgreSQL 16 integration suite (requires Docker)
./mvnw verify
```

- `AiGatewayClientTest` (**3 unit tests**): deterministic 768-dim vector normalization & cosine similarity, heuristic failure classification, provider fallback
- `JobStateMachineTest` (**4 unit tests**): legal/illegal state transitions, exponential backoff math, DLQ capping, crash requeue & replay
- `JobServiceTest` (**7 unit tests**): submission defaults, attempt history lookup & 404 handling, replay conflict guards
- `DlqTriageAndMcpIT` (**1 Testcontainers `pgvector/pgvector:pg16` integration test**): HNSW semantic clustering across similar vs. distinct failures and end-to-end `POST /mcp` cluster replay
- `JobClaimingAndReaperIT` (**3 Testcontainers `pgvector/pgvector:pg16` integration tests**): 8-thread concurrent claiming (`40` jobs / `0` double-claims), reaper heartbeat expiration recovery (`REAPED` history), ordered retry-then-success trace
