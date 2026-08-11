# Soft delete on Job, Run history always preserved

Deleting a Job marks it `deleted_at` rather than removing the row, and the `jobs → job_runs`
foreign key is a plain (RESTRICT) reference — a Job can never be hard-deleted while Runs referencing
it exist, and deleting a Job never touches its Runs.

The alternative — hard delete with `ON DELETE CASCADE` — is simpler (no soft-delete filter to
remember in every query) but destroys the audit trail that run history exists to provide, which is
exactly backwards for a scheduler whose evaluation criteria are about run history being trustworthy
and queryable. This also forced a clean three-way distinction that turned out to be worth having on
its own terms: **Paused** (`enabled=false`, resumable, still schedulable later) vs. **Deleted**
(`deleted_at` set, gone from the API) vs. **absent** (no row, 404) — see CONTEXT.md.
