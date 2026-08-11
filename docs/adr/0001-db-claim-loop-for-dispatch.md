# DB claim loop for dispatch, not an in-memory scheduler or Quartz

We need to decide how Jobs actually get dispatched at their scheduled time. We chose: a periodic
tick claims Due jobs from Postgres with `FOR UPDATE SKIP LOCKED`, advances each one, then dispatches
outside the transaction — all scheduling state lives in the database, not the JVM.

## Considered options

- **In-memory scheduler** (e.g. Spring's `TaskScheduler`, one `ScheduledFuture` per Job): sub-second
  firing precision, no polling — but scheduling state is JVM-local. Two nodes both fire every Job; a
  restart needs a full rehydrate; there's no answer to "how do you scale this" beyond a rewrite.
- **Quartz with a JDBC JobStore**: clustering and misfire handling come for free — but then there's
  nothing left to build or explain about next-run computation or claiming, which is a chunk of what
  this exercise is evaluating.
- **DB claim loop** (chosen): a second instance of this app pointed at the same database is a
  working multi-node deployment with zero additional code — `SKIP LOCKED` means two nodes claiming
  the same due row simply don't block each other, one gets it and the other moves on.

## Consequences

Firing precision is bounded by the tick interval (1s default), not sub-millisecond — an explicit,
acceptable trade-off for a cron-granularity (minute-resolution) scheduler.
