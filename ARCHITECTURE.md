# Architecture

An interview-explainable walkthrough of how `clocksmith` fits together and what happens at each
state. Companion to [README.md](README.md) (what it does), [CONTEXT.md](CONTEXT.md) (vocabulary —
this doc uses its terms: Job, Occurrence, Due, Run, Run Status, Misfire, Misfire Policy, Overlap,
Handler, Paused, Deleted), [docs/adr/](docs/adr/) (why), and [WRITEUP.md](WRITEUP.md) (trade-offs,
AI usage, known limitations).

## ELI10 — the simple version

Think of a Job like setting an alarm clock, except the "alarm clock" is a row in a database table,
not something living inside the app.

- **Registering a Job** ("run this every minute, POST to this URL") is just writing down: *what to
  do*, and *when to next do it*. That "when" is stored as one timestamp,
  `next_run_at`, sitting in a Postgres table called `jobs`.
- **The app checks the clock, not the other way around.** Once a second, the app asks the database:
  "anyone whose alarm time has passed?" If yes, it does the work (call the webhook, sleep, whatever),
  writes down what happened in a table called `job_runs` (succeeded? failed? how long did it take?),
  and resets that Job's alarm to the next time it should go off.
- **The database is the source of truth, not the app's memory.** If you kill the app and start it
  again, nothing is lost — the alarm times are sitting safely in the table the whole time. The app
  restarting is like you waking up and looking at the clock again; the clock itself never stopped.
- **Two copies of the app can watch the same table** and it still works, because the database itself
  refuses to let two copies grab the same alarm at once (`SKIP LOCKED` — one copy says "mine",
  the other says "fine, I'll take the next one").
- **A Job can't run twice at the same time.** If an alarm is still going off (a slow Run) when the
  *next* alarm time arrives, the second one is recorded as "SKIPPED, previous one was still running"
  instead of running on top of it. That's enforced by the database itself refusing to insert a second
  "currently running" row for the same Job — not by the app remembering anything.
- **If the app was asleep when an alarm should've rung** (a "Misfire" — the app was down), each Job
  has a policy for what to do about the backlog it missed: either fire once for the oldest missed
  alarm and move on (**SKIP**), or ring for every single one it missed, oldest first, up to a cap
  (**CATCH_UP**).

Everything below is the same five ideas, with the actual code, SQL, and diagrams behind them.

## The one idea everything else follows from

**All scheduling state lives in Postgres, not the JVM.** The app itself is stateless. A Job's entire
scheduling state is one column: `jobs.next_run_at`. The API writes it, the scheduler reads and
advances it, and neither talks to the other in-process. That single fact is why a second app instance
pointed at the same database is a working multi-node deployment, why a restart loses nothing, and why
the test suite can fake time instead of sleeping.

## Core components

| Layer | Component | Responsibility |
|---|---|---|
| API | [`JobController`](src/main/java/com/clocksmith/api/JobController.java), [`RunController`](src/main/java/com/clocksmith/api/RunController.java) | HTTP surface — validate, compute the first `next_run_at`, read Run history |
| API | [`ApiExceptionHandler`](src/main/java/com/clocksmith/api/ApiExceptionHandler.java) | `@RestControllerAdvice`; maps 4 exception types to one `{error, message}` envelope |
| Schedule | [`SchedulerLoop`](src/main/java/com/clocksmith/schedule/SchedulerLoop.java) | The 1s tick; dispatches onto virtual threads; reaps orphaned Runs on startup |
| Schedule | [`ClaimService`](src/main/java/com/clocksmith/schedule/ClaimService.java) | The `@Transactional` claim-and-advance; Misfire Policy planning |
| Schedule | [`CronEvaluator`](src/main/java/com/clocksmith/schedule/CronEvaluator.java) | Pure next-Occurrence computation, timezone-aware |
| Execute | [`HandlerRegistry`](src/main/java/com/clocksmith/execute/HandlerRegistry.java) + [`JobHandler`](src/main/java/com/clocksmith/execute/JobHandler.java) | The extension seam — `HTTP` / `SLEEP` / `FAIL` today |
| Store | [`JobStore`](src/main/java/com/clocksmith/store/JobStore.java), [`JobRunStore`](src/main/java/com/clocksmith/store/JobRunStore.java) | Plain `JdbcTemplate` SQL — where the correctness invariants actually live |
| Cross-cutting | [`ClockConfig`](src/main/java/com/clocksmith/ClockConfig.java) | The `Clock` bean — the seam that makes time testable |

Two seam facts worth stating unprompted:

- Only **`JobController`** and **`SchedulerLoop`** take a `Clock`. Every other class — `ClaimService`,
  both stores — receives `Instant now` as a plain method parameter instead. There is **no**
  `Instant.now()` call anywhere in `src/main`. Time enters the system at exactly two edges.
- `HandlerRegistry`'s constructor takes `List<JobHandler>` — Spring injects every bean implementing
  the interface, and the map is built by streaming on `type()`. Adding a Handler is "add a
  `@Component`" — no enum, no switch, no config edit. (`toUnmodifiableMap` also means two Handlers
  claiming the same `type()` fail application **startup**, not silently shadow each other.)

## Component diagram

```mermaid
flowchart LR
    client[Client] -->|"HTTP"| api["JobController / RunController"]
    api -->|"INSERT / UPDATE / SELECT"| db[("Postgres<br/>jobs, job_runs")]

    tick["SchedulerLoop<br/>(1s tick)"] -->|"claim + advance"| db
    tick -->|"dispatch, one virtual<br/>thread per Job"| handlers["JobHandler<br/>(HTTP / SLEEP / FAIL)"]
    handlers -->|"succeed / fail"| db

    style db fill:#2b6cb0,color:#fff
```

**API and scheduler share no in-process state — only the `jobs` table.** A Job registered via HTTP
becomes visible to the scheduler purely because a row now satisfies `claimDue`'s WHERE clause.

### Happy flow

The path every Job takes when nothing goes wrong.

```mermaid
flowchart LR
    A["POST /jobs<br/>register the Job"] --> B["tick claims it<br/>FOR UPDATE SKIP LOCKED"]
    B --> C["dispatch onto a<br/>virtual thread"]
    C --> D["Handler executes<br/>(HTTP / SLEEP / FAIL)"]
    D --> E["Run recorded SUCCEEDED"]
    E -->|"next Occurrence"| B
```

**Expectation**: `POST /jobs` returns 201 with a `nextRunAt` on the next minute boundary. When that
minute arrives, `GET /jobs/{id}/runs` shows exactly one new Run per Occurrence, `status: "SUCCEEDED"`,
a non-null `durationMs`, `scheduledFor` on the minute and `startedAt` a few hundred ms later (tick
latency). This repeats forever, unattended, with no drift — each `bumpNextRunAt` computes the next
Occurrence fresh from the cron expression.

**How to test**: [DEMO.md](DEMO.md) beats 1 & 3 walk this live against a real webhook. For an
automated check, [`SchedulerLoopTest`](src/test/java/com/clocksmith/schedule/SchedulerLoopTest.java)
(`firesAtScheduledTimeAndRecordsSuccessWithDuration`) proves it with a fake clock in milliseconds;
[`SchedulerEndToEndTest`](src/test/java/com/clocksmith/schedule/SchedulerEndToEndTest.java) proves
the real `@Scheduled` loop actually does it against real time.

### Other flows

What happens off the happy path — each is a real, recorded outcome, not a crash or a silent drop.

| Flow | Trigger | Expectation | How to test |
|---|---|---|---|
| **Failure** | Handler throws (e.g. webhook returns non-2xx) | Run recorded `FAILED` with the exception's message in `error`; the tick itself doesn't crash, and the Job's *next* Occurrence still fires normally | [DEMO.md](DEMO.md) beat 4 (live, `HTTP 500`); [`SchedulerLoopTest`](src/test/java/com/clocksmith/schedule/SchedulerLoopTest.java) `firesAtScheduledTimeAndRecordsFailureWithError` |
| **Overlap** | A Job's next Occurrence comes due while its previous Run is still `RUNNING` | Second Run is written as `SKIPPED`, `error: "previous run still active"` — never two `RUNNING` rows for one Job, enforced by the `one_active_run_per_job` partial unique index, not app code | [DEMO.md](DEMO.md) beat 5 (live, `SLEEP` Job); [`OverlapTest`](src/test/java/com/clocksmith/schedule/OverlapTest.java) `secondOccurrenceIsSkippedWhilePreviousRunIsStillActive` |
| **Misfire — SKIP policy** | App was down (or `next_run_at` is stale); at least one Occurrence was missed | Exactly one new Run, for the *earliest* missed Occurrence; the rest of the backlog is discarded, `next_run_at` jumps straight to the next future Occurrence | [DEMO.md](DEMO.md) beat 6, second half; [LOCAL_TESTING.md](LOCAL_TESTING.md) §6.3; [`MisfirePolicyTest`](src/test/java/com/clocksmith/schedule/MisfirePolicyTest.java) `skipFiresOnceAndJumpsPastTheBacklog` |
| **Misfire — CATCH_UP policy** | Same trigger as above, different per-Job policy | One new Run **per missed Occurrence**, oldest first, run sequentially (not concurrently) on the Job's own thread, capped at `catch-up-max-occurrences` (100) | [DEMO.md](DEMO.md) beat 6, first half (live, 5-Run burst); [`MisfirePolicyTest`](src/test/java/com/clocksmith/schedule/MisfirePolicyTest.java) `catchUpReplaysEveryMissedOccurrence`, `catchUpCapsReplayAndDropsTheRest` |
| **Claim race** | Two ticks (same node or two nodes) both try to claim/record the same due Job at once | Exactly one wins — `SKIP LOCKED` means the loser's claim query simply returns nothing for that row; if both somehow reach the insert, `runs_dedupe` rejects the second and it's silently ignored (`ALREADY_RECORDED`) — no duplicate Run, no crash | [LOCAL_TESTING.md](LOCAL_TESTING.md) §6.4 (live, two real processes); no single-process unit test exercises two *processes* — this is the honest gap called out below |
| **Restart mid-Run** | The app process dies while a Run is `RUNNING` | On next boot, `reapOnStartup` marks every `RUNNING` row `FAILED`, `error: "orphaned by restart"`, duration computed from real elapsed time | [LOCAL_TESTING.md](LOCAL_TESTING.md) §6.2 (live, `kill -9`); no unit test — this needs a real process kill, which a fake clock can't simulate |
| **Soft delete** | `DELETE /jobs/{id}` | Job vanishes from `GET /jobs` and 404s on `GET /jobs/{id}`; `GET /jobs/{id}/runs` still returns its full history — deleting a Job never deletes its Runs | [DEMO.md](DEMO.md) beat 7; [`JobControllerTest`](src/test/java/com/clocksmith/api/JobControllerTest.java) `softDeleteHidesJobButKeepsItsRunHistory` |

## The schema, and what the database enforces

### `jobs`

| Column | Type | Null? | Default |
|---|---|---|---|
| `id` | `uuid` | NOT NULL (PK) | — |
| `name` | `text` | NOT NULL | — |
| `cron_expr` | `text` | NOT NULL | — |
| `timezone` | `text` | NOT NULL | `'UTC'` |
| `handler_type` | `text` | NOT NULL | — |
| `payload` | `jsonb` | NOT NULL | `'{}'` |
| `misfire_policy` | `text` | NOT NULL | `'SKIP'` |
| `enabled` | `boolean` | NOT NULL | `true` |
| `next_run_at` | `timestamptz` | nullable | — |
| `deleted_at` | `timestamptz` | nullable | — |
| `created_at`, `updated_at` | `timestamptz` | NOT NULL | app-supplied |

`handler_type` and `misfire_policy` are bare `text` with a comment, no CHECK constraint, no Postgres
enum — domain-value enforcement is entirely in Java (`MisfirePolicy.valueOf`, and
`HandlerRegistry.supports` at request time).

### `job_runs`

| Column | Type | Null? |
|---|---|---|
| `id` | `uuid` | NOT NULL (PK) |
| `job_id` | `uuid` | NOT NULL, `REFERENCES jobs(id)` — plain reference, no `ON DELETE` clause |
| `status` | `text` | NOT NULL |
| `scheduled_for`, `started_at` | `timestamptz` | NOT NULL |
| `finished_at` | `timestamptz` | nullable |
| `duration_ms` | `bigint` | nullable |
| `error` | `text` | nullable |

The FK having no `ON DELETE` clause means a hard `DELETE FROM jobs` is rejected once Runs exist for
it — part of why Job deletion is soft (see [docs/adr/0004](docs/adr/0004-soft-delete-preserves-run-history.md)).

### The three indexes doing the real work

Quoted verbatim from [V1__init.sql](src/main/resources/db/migration/V1__init.sql):

```sql
CREATE UNIQUE INDEX jobs_name_active ON jobs (name) WHERE deleted_at IS NULL;
```
At most one non-Deleted Job may hold a given name. A name frees up the moment its Job is Deleted.

```sql
CREATE UNIQUE INDEX one_active_run_per_job ON job_runs (job_id) WHERE status = 'RUNNING';
```
**Partial unique.** No Overlap is possible — a Job cannot have two RUNNING Runs. Because the index is
partial, terminal Runs (SUCCEEDED/FAILED/SKIPPED) are invisible to it, so history is unbounded while
in-flight is capped at exactly one.

```sql
CREATE UNIQUE INDEX runs_dedupe ON job_runs (job_id, scheduled_for);
```
**Not partial** — unconditional across every status. One Run per (Job, Occurrence), ever, in any
status. This is what makes a race between two claimers idempotent instead of double-recorded.
Consequence worth stating out loud: a SKIPPED or FAILED row **permanently occupies** that
Occurrence's slot — there is no retry-in-place for the same `scheduled_for`.

Plus three plain performance indexes: `jobs_due` (mirrors `claimDue`'s WHERE exactly, so that query
is index-only), `runs_recent` and `runs_by_job` (column order matches the keyset `ORDER BY` exactly).

**The framing sentence:** mutual exclusion (Overlap) and idempotency (double-dispatch) are **database
invariants, not application locks** — which is why they hold across processes, not just across
threads in one JVM.

## Request lifecycle: `POST /jobs`

```mermaid
sequenceDiagram
    participant C as Client
    participant J as JobController
    participant CE as CronEvaluator
    participant DB as Postgres

    C->>J: POST /jobs {name, cronExpr, handlerType, ...}
    J->>J: @Valid @NotBlank (name, cronExpr, handlerType)
    J->>J: ZoneId.of(timezone ?? "UTC")
    J->>J: requireSupportedHandler(handlerType)
    J->>J: parseMisfirePolicy(misfirePolicy ?? SKIP)
    J->>CE: next(cronExpr, zone, clock.instant())
    CE-->>J: firstRun (parses cronExpr internally)
    J->>DB: INSERT INTO jobs (...)
    DB-->>J: DuplicateKeyException if active name taken
    J-->>C: 201 JobResponse
```

Validation is eager and ordered — each step can 400 before the next runs, so a malformed request
never reaches the database. Duplicate active name isn't pre-checked in Java at all: it's caught
entirely by `jobs_name_active`, surfacing as `DuplicateKeyException` → 409.

One property worth being precise about: `CronEvaluator.next` starts its search at `+1 minute`
([CronEvaluator.java:92](src/main/java/com/clocksmith/schedule/CronEvaluator.java#L92)) — **strictly
after** `from`, never equal to it. A Job created at 10:00:00 on `0 * * * *` first fires at 11:00,
never in the current minute.

## The tick: what happens every second

```mermaid
sequenceDiagram
    participant S as SchedulerLoop
    participant CS as ClaimService
    participant DB as Postgres
    participant H as JobHandler

    loop every 1s
        S->>CS: claimAndAdvance(now)
        activate CS
        CS->>DB: BEGIN
        CS->>DB: SELECT ... WHERE enabled AND deleted_at IS NULL<br/>AND next_run_at <= now<br/>ORDER BY next_run_at LIMIT 50<br/>FOR UPDATE SKIP LOCKED
        CS->>CS: planOccurrences(job, now) — Misfire Policy branch
        CS->>DB: UPDATE jobs SET next_run_at = ...
        CS->>DB: COMMIT
        deactivate CS
        Note over DB: row locks released HERE — before any Run executes
        CS-->>S: List<ClaimedJob>
        S->>H: dispatch, one virtual thread per Job
        H->>DB: openRunning -> execute -> succeed/fail
    end
</br>
```

Two design facts this ordering exists to produce:

1. **Row locks are held for microseconds**, not for the duration of a Run — `bumpNextRunAt` happens
   and the transaction commits *before* any Handler code runs. The Handler runs outside any
   transaction.
2. A Job's claimed Occurrences run **sequentially within that Job's own virtual thread**, while
   different Jobs execute fully concurrently. That's what makes a CATCH_UP replay of N Occurrences
   "one after another," not "N at once."

`claimDue`'s exact SQL ([JobStore.java:87-93](src/main/java/com/clocksmith/store/JobStore.java#L87-L93)):

```sql
SELECT * FROM jobs
WHERE enabled AND deleted_at IS NULL AND next_run_at <= ?
ORDER BY next_run_at
LIMIT ?
FOR UPDATE SKIP LOCKED
```

`SKIP LOCKED` is the multi-node primitive: a second node's tick simply doesn't block on a row the
first node already claimed — it skips it and moves on. Zero coordination beyond what Postgres
already gives for free.

## Misfire Policy — SKIP vs CATCH_UP

`job.getNextRunAt()` is *the Occurrence that made this Job Due* — and it may be stale if the
scheduler was down. That staleness is the entire mechanism behind a Misfire.

From [`ClaimService.planOccurrences`](src/main/java/com/clocksmith/schedule/ClaimService.java#L58-L77):

- **SKIP** — `List.of(due)`, then `nextRunAt = cron.next(zone, now)`. One Run, for the **earliest**
  missed Occurrence; the rest of the backlog is discarded by jumping straight to the next future one.
- **CATCH_UP** — walks `occurrence = cron.next(...)` while `!occurrence.isAfter(now)`, collecting
  each into the Run list, capped at `catch-up-max-occurrences` (100, in
  [application.yml](src/main/resources/application.yml)). Only jumps past the backlog if the cap was
  actually hit.

**Worked example** — scheduler down 5 real minutes on `* * * * *`:

| Policy | Runs produced | `scheduledFor` values | `startedAt` spacing |
|---|---|---|---|
| SKIP | 1 | the earliest missed minute only | — |
| CATCH_UP | 5 | all 5 missed minutes, oldest first | seconds apart (sequential on one thread), not simultaneous |

This is exactly why [`JobRun`](src/main/java/com/clocksmith/domain/JobRun.java) tracks both
`scheduledFor` (the Occurrence) and `startedAt` (when the scheduler actually opened it) — under a
CATCH_UP replay they diverge by design, and that gap is the whole point of recording both.

## Run Status state machine

```mermaid
stateDiagram-v2
    [*] --> RUNNING: openRunning()<br/>INSERT status='RUNNING'
    RUNNING --> SUCCEEDED: succeed()<br/>Handler returns normally
    RUNNING --> FAILED: fail()<br/>Handler throws
    RUNNING --> FAILED: reapOrphanedRuns()<br/>error='orphaned by restart'
    [*] --> SKIPPED: recordSkipped()<br/>Overlap: previous Run still RUNNING
```

RUNNING is the only non-terminal status, and it's exactly what `one_active_run_per_job` polices.
FAILED has two distinct writers — a Handler exception, or the startup reaper — distinguishable only
by the `error` text. SKIPPED is written with `duration_ms = 0` and the human-readable reason in the
`error` column, never by the SKIP Misfire Policy — SKIPPED is always caused by an Overlap.

## Conflict handling — the two `RunConflictException` reasons

The subtlest code in the repo. `openRunning` catches `DataIntegrityViolationException`, unwraps to
`PSQLException`, and reads the **Postgres constraint name** off the server error
([JobRunStore.java:126-139](src/main/java/com/clocksmith/store/JobRunStore.java#L126-L139)):

| Constraint that fired | Reason | What `SchedulerLoop` does |
|---|---|---|
| `one_active_run_per_job` | `ALREADY_RUNNING` | writes a **SKIPPED** Run ("previous run still active") |
| `runs_dedupe` | `ALREADY_RECORDED` | does nothing, returns |
| anything unrecognized | `ALREADY_RECORDED` (fail-safe default) | does nothing, returns |

That asymmetry *is* the reason two reasons exist: an Overlap deserves a visible, queryable audit
row — a Job legitimately tried to fire twice. Losing a claim race to another node on the exact same
Occurrence is not an event worth recording; nothing wrong happened, one node just lost.

## Cron engine

**Format**: 5 whitespace-separated fields, `minute hour day-of-month month day-of-week`, ranges
0-59 / 0-23 / 1-31 / 1-12 / 0-7 (0 and 7 both mean Sunday). Every field supports `*`, single values,
comma lists, ranges (`a-b`), steps (`*/n`), and range-with-step (`a-b/n`). **Not** supported: month/day
names, Quartz extensions (`L`, `W`, `#`, `?`), a seconds field. Parsing happens once into six
`boolean[]` lookup tables; `next()` is then pure array indexing, never re-parsing.

### The field-wise jump

```java
while (t.isBefore(limit)) {
    if (!months[t.getMonthValue()]) { t = startOfNextMonth(t); continue; }
    if (!dayMatches(t))             { t = startOfNextDay(t);   continue; }
    HourStep step = stepToNextMatchingHour(t);
    if (step.satisfiesOccurrence()) return step.time().toInstant();
    if (!step.time().equals(t))     { t = step.time(); continue; }
    if (!minutes[t.getMinute()])    { t = ZonedDateTime.of(t.toLocalDateTime().plusMinutes(1), t.getZone()); continue; }
    return t.toInstant();
}
throw new NoFutureOccurrenceException(source);
```

The mechanism, precisely: **on a mismatch, advance the coarse field by one unit and reset every
finer field to its minimum**, then re-enter the loop from the top. Month mismatch jumps to day 1,
midnight, of next month; day mismatch jumps to midnight of tomorrow; hour mismatch jumps to the next
hour boundary. Only once month, day, and hour all match does it step minute-by-minute. Be exact if
pressed: this is **coarse-to-fine restart, not a next-set-bit lookup** — a few hundred loop passes
worst case (bounded by `SEARCH_HORIZON_YEARS = 4`, chosen so a leap-day expression like `0 0 29 2 *`
always resolves within one leap cycle) instead of ~2.1 million minute-by-minute ticks. A next-set-bit
search over the bitmap would be the legitimate next optimization, and it's fair to name that if asked
why it isn't already done that way.

**DOM/DOW OR semantics**: when both day-of-month and day-of-week are restricted (neither is literal
`*`), a day matches if *either* matches — standard cron semantics, not an AND. Sharp edge worth
volunteering: `domIsStar`/`dowIsStar` are literal string-equals-`"*"` checks at parse time, so a
semantically-equivalent field like `1-31` counts as *restricted* and flips OR mode on even though its
value set is identical to `*`. Defensible — real cron implementations use the same test — but it's a
deliberate choice, not an accident.

**DST**: on a spring-forward night, an hour that never occurs locally (e.g. 2:00-2:59 doesn't exist)
is detected via `ZoneId.getRules().getTransition(...)`, and the Occurrence fires at the instant the
clock jumps forward — so `30 2 * * *` fires at **3:00, not 3:30**; the minute field is deliberately
abandoned for that one Occurrence. On a fall-back night, the same local hour happens twice; the fix
that makes it fire only once is stepping the **local date-time**, not the instant:

> Local-clock advance, not instant advance: `plusMinutes()` on a `ZonedDateTime` adds to the instant
> time-line, which during a fall-back overlap would walk straight through the repeated hour a second
> time. Stepping the local date-time and re-resolving guarantees each local minute-of-day is visited
> at most once.
> — [CronEvaluator.java:112-119](src/main/java/com/clocksmith/schedule/CronEvaluator.java#L112-L119)

This line has a story worth having ready: the first version used instant-based `plusMinutes` and
fired **twice** on a real fall-back night. `DstTest` and the differential test — which the human
insisted exist before writing anything else — caught it immediately. *"I would not have caught this
by reading the code — only by demanding the test existed."* (WRITEUP §2.1)

## Keyset pagination

Offset pagination degrades under concurrent inserts and gets slower with page depth; keyset doesn't,
and it's why [`Page`](src/main/java/com/clocksmith/store/Page.java) deliberately carries **no total
count** — that's what keeps this O(page), not O(offset).

Cursor ([`RunCursor`](src/main/java/com/clocksmith/store/RunCursor.java)) is URL-safe base64,
no padding, of the plaintext `"<epochMillis>:<uuid>"` — opaque to callers, not signed or encrypted.
The keyset predicate is a **Postgres row-value (tuple) comparison**:

```sql
... AND (started_at, id) < (?, ?)
ORDER BY started_at DESC, id DESC
LIMIT ?          -- limit + 1
```

One tuple `<` handles ties correctly (the `id` tiebreaker) and matches the `runs_recent (started_at
DESC, id DESC)` index directly — no OR-expanded predicate needed. The `+1` row is a pure probe to
detect whether another page exists; it's trimmed off and never returned to the caller.

## Testing strategy

The `Clock` bean ([`ClockConfig`](src/main/java/com/clocksmith/ClockConfig.java)) is the seam: tests
`@Import` a `TestClockConfig` that registers a `@Primary` `MutableClock`, so "10 minutes of missed
Occurrences after a restart" is a millisecond-fast test, not a real sleep. The deliberate
counterweight is `SchedulerEndToEndTest`, which runs against the **real** clock and the real
`@Scheduled` loop — so the fake-clock tests can't hide a scheduler that was never actually wired up.
`CronDifferentialTest` is the correctness oracle: ≈2,700 (field-combination × instant) comparisons
against Spring's own `CronExpression`. See [LOCAL_TESTING.md](LOCAL_TESTING.md) for how to run all
of this, including real-process scenarios (real crash, real multi-node race, real webhook target)
that the fake-clock unit tests can't exercise.

## Scaling and failure modes

- **Multi-node**: works because of `FOR UPDATE SKIP LOCKED` plus the two unique indexes — a second
  claimer never blocks, it just skips a row the first one already has, and `runs_dedupe` backstops
  even a hypothetical double-claim. *Caveat, stated plainly*: nothing in this repo has actually run
  two instances against one database — see "Known gaps" below for the one place that claim needs
  qualifying.
- **Restart mid-Run**: `@PostConstruct reapOnStartup` runs once at boot, marking every RUNNING row
  FAILED with `error = 'orphaned by restart'`, duration computed in SQL from `now - started_at`.
- **Backlog**: `claim-batch-size: 50` bounds work per tick. 120 Jobs due the same minute drain over 3
  ticks (3 real seconds), not one giant batch.
- **Firing precision**: bounded by the 1s tick — two orders of magnitude finer than cron's
  one-minute resolution, which is the argument for why the lost precision is unobservable in
  practice ([docs/adr/0001](docs/adr/0001-db-claim-loop-for-dispatch.md)).

## Known gaps and likely interviewer probes

### Already documented in the repo — lead with the concession, then the mechanism

- **"You claim multi-node but never ran two nodes."** Conceded directly in WRITEUP §4. Answer: explain
  `SKIP LOCKED` + both unique indexes, and that [LOCAL_TESTING.md §6.4](LOCAL_TESTING.md) is the
  written procedure to actually demo it if asked to.
- **"The brief said 'command' — why no shell exec?"** [docs/adr/0003](docs/adr/0003-no-shell-execution.md):
  an unauthenticated `POST /jobs` that runs shell is remote code execution as an API feature, and this
  exercise has no authn layer. `HTTP` covers the same real need in the same shape real cloud
  schedulers use — EventBridge, Cloud Scheduler dispatch via HTTP/event, not shell.
- **"How do you know your cron logic is correct?"** [docs/adr/0002](docs/adr/0002-hand-rolled-cron-with-library-oracle.md) +
  the differential oracle + the real DST bug story above — hand-rolled *and* checked against a
  library, because the brief wants both explainability and correctness evidence.
- Also already conceded in WRITEUP §4: no retries/backoff/DLQ on a FAILED Run; no auth, no rate
  limiting; CATCH_UP's cap silently drops backlog beyond it (logged, not surfaced in the API
  response); the differential test pins day-of-week to `*` for every generated case, so the DOM/DOW
  OR-rule interaction is covered only by hand-written unit tests, not the sweep; no stdout/stderr
  capture; no metrics beyond `/actuator/health`.

### Found while writing this doc — not yet in the repo, documented here, deliberately not fixed

1. **`GET /jobs/{id}/runs` doesn't clamp `limit`.** `GET /runs` clamps to `[1, 500]`
   ([RunController.java:36](src/main/java/com/clocksmith/api/RunController.java#L36)); the per-job
   endpoint passes the raw query param straight through
   ([JobController.java:134](src/main/java/com/clocksmith/api/JobController.java#L134)). `?limit=0`
   against a job with any Run history throws `IndexOutOfBoundsException` → 500 (the "fetch limit+1
   as a probe" logic assumes `limit >= 1`). `?limit=-1` sends a negative `LIMIT` to Postgres.
2. **`succeed`/`fail` have no `WHERE status = 'RUNNING'` guard.** Both update by `id` alone. If a Run
   gets reaped to FAILED by `reapOrphanedRuns` on restart, but the *original* process wasn't actually
   dead (a false-positive reap, or a slow shutdown), it can still call `succeed` afterward and flip
   the row back to SUCCEEDED — a terminal status overwriting another terminal status.
3. **`reapOrphanedRuns` is unscoped to a node.** It's `WHERE status = 'RUNNING'`, full stop — no
   `claimed_by`/lease/heartbeat column exists on `job_runs`. Booting a second scheduler node marks
   **every other node's** in-flight Runs `'orphaned by restart'`, not just its own. Claiming is
   genuinely multi-node safe (§ above); startup reaping is single-node-only by construction. This is
   the most valuable of the three to volunteer unprompted — it directly qualifies the multi-node
   claim with a concrete mechanism.
4. **Minor**: `NoFutureOccurrenceException` extends plain `RuntimeException` and matches no handler in
   `ApiExceptionHandler`, so `POST /jobs` with an unsatisfiable cron like `0 0 30 2 *` (February never
   has a 30th) returns **500, not 400**.
5. **Minor**: `CronEvaluator.startOfNextHour` (line 154) is unused dead code —
   `stepToNextMatchingHour` inlines the same logic instead of calling it. Also, ADR 0002 states "~1500"
   differential comparisons; the test as written computes ≈2,700 — a documentation-vs-code drift, not
   a correctness issue.

## A 3-minute verbal walkthrough

A spine to rehearse rather than read: *"All scheduling state lives in Postgres — the app itself is
stateless. Every second, the scheduler claims Due jobs with `SELECT ... FOR UPDATE SKIP LOCKED`,
advances `next_run_at`, and commits — before it ever runs anything, so row locks are held for
microseconds, not for the duration of a run. Two partial unique indexes turn 'no overlapping runs of
the same job' and 'no duplicate recording of the same occurrence' into database invariants instead of
application-level locks — which is why they hold even with two processes racing, not just two threads.
Cron itself is hand-rolled — a field-wise jump, month down to minute — but it's differentially tested
against Spring's own cron parser across a few thousand cases, because I wanted both 'I can explain
this' and 'I have evidence it's correct,' and those turned out to require different things. Every
class that needs 'now' takes a `Clock` bean instead of calling `Instant.now()`, so tests fake time and
run in milliseconds — except one, which deliberately runs against the real clock and the real
scheduler loop, so the fake-clock tests can't hide something that was never actually wired up."*
