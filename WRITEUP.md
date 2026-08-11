# Write-up

## 1. What did I ask the AI to do, and what did I decide myself?

Before any code, I ran a structured interview with Claude (the `grill-with-docs` workflow) that
forced a decision, with stated trade-offs, on every fork before writing a line: stack (Spring Boot +
Maven), datastore (Postgres + Testcontainers, for the `SKIP LOCKED` multi-node story), dispatch
mechanism (DB claim loop over in-memory scheduling or Quartz), cron approach (hand-rolled +
differential-tested against Spring's `CronExpression`), what a Job's "command" actually means
(a handler registry, not shell exec), misfire policy, overlap policy, timezone/DST handling,
pagination, and delete semantics. I picked every option; Claude's job was to lay out the real
trade-offs and a recommendation, not to decide for me. That interview is captured as the plan this
was built from, and CONTEXT.md/docs/adr/ are the durable record of the vocabulary and the decisions.

From there, Claude wrote essentially all of the code, the schema, the tests, and this documentation
directly, against that agreed design. My role during the build was reviewing what it produced,
running the test suite myself at each stage, and directing fixes when something was wrong (below).

## 2. Where did I override, correct, or throw away the AI's output — and why?

- **A real DST bug, caught by the tests we asked for.** The first `CronEvaluator` fired twice on a
  fall-back night (1 AM occurring twice) because minute-stepping used `ZonedDateTime.plusMinutes`,
  which is instant-based and walks straight through a repeated hour. The differential/DST tests
  (which I insisted on having before touching anything else) caught it immediately; the fix was
  switching that one line to local-date-time arithmetic. I would not have caught this by reading the
  code — only by demanding the test existed.
- **JPA → plain `JdbcTemplate`, mid-build.** I'd scaffolded with `spring-boot-starter-data-jpa` and
  Hibernate's `jsonb` JSON mapping for the payload column. I cut it once it became clear it was
  adding mapping risk (Hibernate's JSON type support, `@JdbcTypeCode`, format-mapper config) for a
  schema this small, with no real benefit — explicit SQL via `JdbcTemplate` is also the more
  defensible choice to walk through live, line by line.
- **A Spring bean-override bug that silently broke test determinism.** A test's fake `Clock` was
  getting shadowed by the production one because two same-named beans across different Spring test
  contexts resolve by processing order, which isn't something to depend on. I made it use a distinct
  bean name plus `@Primary` instead of relying on `allow-bean-definition-overriding` — an explicit
  fix rather than a "seems to work now" one.
- **Environment fights, not design fights.** This machine had no JDK/Maven at all (installed both),
  and this machine's Docker Desktop rejected the old `docker-java` client bundled with the
  Spring-Boot-managed Testcontainers version — fixed by pinning `testcontainers.version` up rather
  than downgrading Docker. Testcontainers' default per-class container lifecycle also doesn't survive
  multiple Spring contexts sharing one static field the way this test suite needed; switched to the
  documented "singleton container" pattern.
- **Rejected the most literal reading of the brief.** "Register a job with a command" most directly
  suggests shell exec. I turned that down — an unauthenticated `POST /jobs` that runs shell is remote
  code execution as an API feature — in favor of a small open handler registry. Documented in
  docs/adr/0003.

## 3. Biggest trade-offs

- **DB claim loop over an in-memory scheduler or Quartz.** Costs sub-second firing precision
  (bounded by the 1s tick); buys a multi-node story that's a sentence ("point a second instance at
  the same database") instead of a rewrite, and keeps next-run computation something I built and can
  explain rather than something Quartz does for me. (ADR 0001)
- **Hand-rolled cron, checked against a library, rather than either alone.** Costs the time to write
  a differential test and scope it carefully around the one place standard-cron and Quartz-style
  semantics disagree (dom/dow both restricted); buys both explainability and correctness evidence,
  which the brief asks for explicitly. (ADR 0002)
- **Explicit SQL over an ORM.** Costs more boilerplate per query; buys a codebase where every
  statement — especially the `SKIP LOCKED` claim and the two partial unique indexes doing the real
  correctness work — is visible and explainable without also explaining Hibernate's behavior.

## 4. What's missing, or what I'd do with another day

- **Multi-node is only proven by the schema, not exercised.** `SKIP LOCKED` and the two partial
  unique indexes are why it would work; nothing here actually runs two instances against one
  database. That's the natural first thing to demo in a follow-up session.
- **No retries, backoff, or dead-letter queue** on a FAILED run — it's just recorded as FAILED.
- **The Kafka/Redis extension is a named seam** (`JobHandler`), not built. Next: a `KafkaJobHandler`
  that publishes instead of executing in-process.
- **No auth, no rate limiting** on the API.
- **CATCH_UP's cap silently drops backlog beyond it** — logged, but not surfaced anywhere in the API
  response for the caller to see.
- **The cron differential test fixes day-of-week to `*`** for every generated case, so the dom/dow
  OR-rule interaction itself is only covered by a couple of hand-written unit tests, not the
  differential sweep.
- **No stdout/stderr capture from a run**, and no metrics beyond `/actuator/health`.
