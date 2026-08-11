# clocksmith

A small cron-style job scheduler: register jobs on a cron schedule, run them at the right time,
and keep a queryable history of every run.

Built for a take-home exercise — see [WRITEUP.md](WRITEUP.md) for how AI was used while building it,
[CONTEXT.md](CONTEXT.md) for the domain glossary, and [docs/adr/](docs/adr/) for the handful of
decisions worth explaining.

## Stack

Java 21, Spring Boot 3.4 (Web + JDBC, not JPA), PostgreSQL 16, Flyway, JUnit 5 + Testcontainers + Awaitility.

## Install & run

Prerequisites: JDK 21, Maven, Docker (for Postgres — and for the test suite, which uses Testcontainers).

```bash
docker compose up -d          # starts Postgres on localhost:5432
mvn spring-boot:run           # starts the app on localhost:8080; Flyway migrates automatically
```

## Test

```bash
mvn verify                    # unit tests + Testcontainers-backed integration tests + E2E test
```

No Docker running? The pure-logic cron tests (`CronEvaluatorTest`, `CronDifferentialTest`, `DstTest`)
don't need it: `mvn test -Dtest=CronEvaluatorTest,CronDifferentialTest,DstTest`. Everything else spins
up a real Postgres container.

## API

```
POST   /jobs                     register a job
GET    /jobs                     list active jobs
GET    /jobs/{id}                get one job
PATCH  /jobs/{id}                 partial update (cronExpr, timezone, payload, misfirePolicy, enabled)
DELETE /jobs/{id}                 soft-delete (history is preserved)
GET    /jobs/{id}/runs           run history for one job, paginated
GET    /runs                      run history across all jobs, paginated & filterable
GET    /actuator/health
```

Register a job that fires every minute and POSTs to a webhook:

```bash
curl -s -XPOST localhost:8080/jobs -H 'content-type: application/json' -d '{
  "name": "ping-webhook",
  "cronExpr": "* * * * *",
  "handlerType": "HTTP",
  "payload": {"url": "https://example.com/webhook"}
}'
```

Supported `handlerType`s: `HTTP` (POSTs `payload.url`; non-2xx fails the run), `SLEEP` (sleeps
`payload.ms` — for demos/tests), `FAIL` (always throws `payload.message` — for demos/tests).
There is deliberately no shell/exec handler; see
[docs/adr/0003-no-shell-execution.md](docs/adr/0003-no-shell-execution.md).

List recent failed runs, paginated:

```bash
curl -s 'localhost:8080/runs?status=FAILED&limit=20'
# {"items": [...], "nextCursor": "..."}
curl -s 'localhost:8080/runs?status=FAILED&limit=20&cursor=<nextCursor>'
```

Per-job options on create/update:

- `timezone` — an IANA zone id (default `UTC`). Cron fields are evaluated in this zone.
- `misfirePolicy` — `SKIP` (default) fires once for the earliest missed occurrence after downtime
  and jumps straight to the next future one, discarding the rest of the backlog. `CATCH_UP` replays
  every missed occurrence in order, capped at `clocksmith.scheduler.catch-up-max-occurrences` (100).

## How it's put together

- **Dispatch** (`schedule/ClaimService`, `schedule/SchedulerLoop`): a 1-second tick claims due jobs
  with `SELECT ... FOR UPDATE SKIP LOCKED`, advances each one past this occurrence, commits (releasing
  the row lock), then dispatches each job onto its own virtual thread. State lives entirely in
  Postgres, not the JVM — a second instance of this app pointed at the same database is a working
  multi-node deployment with no additional code. See
  [docs/adr/0001-db-claim-loop-for-dispatch.md](docs/adr/0001-db-claim-loop-for-dispatch.md).
- **Cron** (`schedule/CronEvaluator`): hand-rolled, field-wise next-occurrence computation (jumps
  month→day→hour→minute rather than scanning minute-by-minute), differential-tested against Spring's
  own `CronExpression` across ~1500 (field-combination × instant) pairs. See
  [docs/adr/0002-hand-rolled-cron-with-library-oracle.md](docs/adr/0002-hand-rolled-cron-with-library-oracle.md).
- **Overlap**: a partial unique index (`one_active_run_per_job`) makes "no two concurrent runs of the
  same job" a database invariant instead of an application-level lock — correct even with multiple
  scheduler nodes racing each other.
- **Idempotency**: a second partial unique index (`runs_dedupe`, on `(job_id, scheduled_for)`) means
  two nodes claiming the same due job in a race produce one run row, not two.
- **Testability**: every `src/main` class that needs "now" takes a `java.time.Clock` bean instead of
  calling `Instant.now()`. Tests inject a `MutableClock` and drive the scheduler deterministically —
  "fires 10 minutes of missed occurrences after a restart" is a few-millisecond test, not a real sleep.
  One test (`SchedulerEndToEndTest`) deliberately runs against the real clock and the real
  `@Scheduled` loop, so the fake-clock tests can't hide a scheduler that was never actually wired up.

## Deliberately out of scope

Auth, multi-node leader election (the schema supports it; nothing here runs it), a Kafka/Redis-backed
executor (the `JobHandler` interface is the seam — see the ADR), retry/backoff on failure, a DLQ, rate
limiting, run stdout/stderr capture, and metrics beyond `/actuator/health`. See
[WRITEUP.md](WRITEUP.md) for why these were cut and what a next iteration would tackle first.
