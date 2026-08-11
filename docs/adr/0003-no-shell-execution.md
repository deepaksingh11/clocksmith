# No shell/process execution handler

The brief describes a Job's work only as "a command," which most literally suggests shell exec via
`ProcessBuilder`. We deliberately did not build that handler. `handlerType` is an open, registered
set (`HTTP`, `SLEEP`, `FAIL` today); there is no `SHELL`/`EXEC` type and none is planned.

An unauthenticated `POST /jobs` that can run an arbitrary shell command is remote code execution as
a first-class API feature. There's no authn/authz layer in this exercise's scope, which makes that
concrete rather than theoretical. `HTTP` covers the same real-world need (trigger external work) in
the same shape real cloud schedulers use (EventBridge, Cloud Scheduler both dispatch via HTTP/event,
not shell), without the blast radius. If a genuine need for local process execution shows up later,
it should come with its own allowlisting and sandboxing story — not be the default.
