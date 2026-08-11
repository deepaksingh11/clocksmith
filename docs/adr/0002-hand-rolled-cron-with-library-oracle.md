# Hand-rolled cron evaluator, verified against a library

The brief explicitly allows using a cron library but requires being able to explain how the next
run time is computed. We hand-rolled a field-wise next-occurrence evaluator (`CronEvaluator`) and
added a differential test that checks it against Spring's own `CronExpression` across ~1500
(field-combination × instant) pairs, rather than either trusting a library blindly or trusting our
own math with no independent check.

## Considered options

- **Library only** (Spring's `CronExpression` or `cron-utils`): zero risk of a subtle bug, but
  "explain how it's computed" would be answered from reading someone else's code, not from having
  built it — weaker ground in a live follow-up session where the answer needs to hold up one level
  deeper than the README.
- **Hand-rolled only, no oracle**: fully explainable, but "I wrote it myself" isn't evidence it's
  correct — DST and the day-of-month/day-of-week OR rule are exactly the kind of edge a self-written
  evaluator gets subtly wrong without noticing.
- **Both** (chosen): the differential test is deliberately restricted to day-of-week `*` for every
  generated case, sidestepping the one place standard cron and Quartz-style semantics don't agree
  (dom/dow both restricted); DST behavior is instead covered by dedicated, explicit tests
  (`DstTest`) with a stated policy, since that's exactly the area two independent implementations
  are likely to diverge on for uninteresting reasons.
