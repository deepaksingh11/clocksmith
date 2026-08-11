# Job Scheduling

A small system for running work on a recurring schedule and keeping a trustworthy record of what
happened each time it ran.

## Language

**Job**:
A registered, named unit of work with a cron schedule, a handler type, and a payload.
_Avoid_: Task, cron job (the second is fine informally, but "Job" is the term of record)

**Occurrence**:
One instant in time at which a Job's cron schedule says it should fire — a point on the schedule,
whether or not a Run for it has happened yet.
_Avoid_: Trigger time, fire time

**Due**:
A Job is due when it has at least one Occurrence at or before the current time that hasn't produced
a Run yet.

**Run**:
One execution attempt of a Job, corresponding to exactly one Occurrence. Has a status, a scheduled
time, a started time, and — once finished — a finished time and a duration.
_Avoid_: Execution, attempt, invocation

**Run Status**:
RUNNING, SUCCEEDED, FAILED, or SKIPPED. Exactly one Run has RUNNING at a time per Job.

**Misfire**:
The situation where a Job was Due one or more times while nothing was watching it (scheduler
downtime, a delayed tick) — one or more Occurrences accumulated without a Run.

**Misfire Policy**:
Per-Job configuration for handling a Misfire. SKIP produces a Run for only the earliest missed
Occurrence and discards the rest of the backlog. CATCH_UP produces a Run for every missed
Occurrence, oldest first.
_Avoid_: Backfill policy

**Overlap**:
A second Occurrence of a Job becoming Due while a Run from an earlier Occurrence of the same Job
is still RUNNING. Always resolves to a SKIPPED Run for the second Occurrence — Runs of a single Job
never execute concurrently with each other.

**Handler**:
The kind of work a Job performs when it runs (e.g. calling a webhook). Identified by a
`handlerType`; the payload's shape depends on which one.
_Avoid_: Executor, action

**Paused** (Job):
An enabled=false Job. Still exists, still has full Run history, produces no new Runs, resumable.

**Deleted** (Job):
A Job removed via the delete operation. No longer visible or schedulable, but its Run history is
retained and still queryable — deleting a Job never deletes its Runs.

## Relationships

- A **Job** has a cron schedule that defines an infinite sequence of **Occurrences**
- Each **Occurrence**, once acted on, produces at most one **Run**
- A **Run** has exactly one **Run Status** at any point in time
- A **Misfire** produces either one **Run** (SKIP policy) or several (CATCH_UP policy)
- An **Overlap** always produces a SKIPPED **Run**, never a RUNNING one
- A **Deleted Job**'s **Runs** persist; a **Paused Job**'s do too, and it can produce new ones again once resumed

## Example dialogue

> **Dev:** "The scheduler was down for ten minutes. When it comes back, does the Job run ten times?"
> **Domain expert:** "Depends on the Job's Misfire Policy. Most Jobs use SKIP — one Run for the
> Misfire, then it picks up on the normal schedule. A Job where every Occurrence matters, like an
> hourly settlement batch, would use CATCH_UP instead — one Run per missed Occurrence."
>
> **Dev:** "And if that settlement Job is still RUNNING when the next Occurrence comes due?"
> **Domain expert:** "That's an Overlap. The new Occurrence gets a SKIPPED Run, not a queued one —
> we never run two instances of the same Job at once."

## Flagged ambiguities

- "Skip" names two different things: the SKIP Misfire Policy (a per-Job setting) and the SKIPPED
  Run Status (an outcome, always caused by an Overlap, never by the SKIP policy). Resolved: keep
  both names — they're both the most natural English word for what they mean — but never use
  "skip" unqualified; say "SKIP policy" or "SKIPPED run" explicitly.
