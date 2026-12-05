---
id: APP-2
milestone: M1
depends: [JOB-1, APP-1, CLI-1, WF-1]
module: app
owns:
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/jobs/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/prs/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/JobsWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/WorkflowsWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/GitWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/CliWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/AnalyseWiring.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/FindingsWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/**"
  - "modules/app/src/test/resources/api/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/facts/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/facts/**"
  - "modules/workflows/src/main/resources/db/workflows/V002__*.sql"
sec: false
status: ready
---

**Goal:** the jobs and PR REST endpoints with SSE progress, and the Spring wiring that runs the job queue with WF-1's sync handler, so a sync can be enqueued and watched over HTTP.

**Read:** DESIGN §5, §6.1, §12, §13, §14.2, IMPLEMENTATION §2-5 and §8, `modules/app/README.md` (adding module wiring), `modules/jobs/README.md`, `modules/workflows/README.md`, `contracts/openapi.yaml` (`/api/jobs*`, `/api/prs`, `/api/prs/{n}`), `CLAUDE.md`.

**Consumes (do not edit):** `contracts/openapi.yaml`, `jobs` public API (`JobQueue`, `JobEvents`, `Job`, `EnqueueRequest`, `JobFilter`, `JobsModule.SCHEMA`), `workflows.sync` (`SyncHandler`, `SyncSettings`), `git` (`GitModule`), `cli` (`ProcessRunners`, `GitHubCli`), `analyse.facts`, `core.pr.PrSnapshots`, `app.config.SkepticProperties` and the security filters (APP-1, merged: ask the coordinator for changes to them, for example new `skeptic.*` properties, and meanwhile keep a small `@ConfigurationProperties` record in your own package).

**Fakes:** `InMemoryPrSnapshots`, `RecordingJobEvents`, `MutableClock`, `TestDatabase`, `ScriptedProcessRunner`. Spring slice or full-context tests with fakes as beans.

**Deliver:**

- Wiring classes: `JobsWiring` (queue, events, ledger, started and stopped with the context), `WorkflowsWiring` (SQLite `PrSnapshots`, `SyncHandler` registered for `SYNC`, `SyncSettings` from properties: `gh` and `linear` paths resolved to absolute paths, recorder main `dev.joao.skeptic.app.RecorderMain` with the app's own classpath and java), `GitWiring`, `CliWiring`, `AnalyseWiring`.
- A SQLite `FactsStore` in `workflows` (none exists yet, WF-1 only used `InMemoryFactsStore`), saved per (PR, head), with a migration `db/workflows/V002__facts.sql`, passing `FactsStoreContract`.
- `/api/jobs`: list (filters from the contract), enqueue (deduplicated on type, PR, head, params), detail with stages, cancel, resume (AI jobs only: answer with the contract's error until WF-2 registers a review handler).
- `/api/jobs/{id}/events`: SSE, event `id` is the sequence number, `data` a `JobEvent`, replays from `Last-Event-ID`, closes on a terminal status.
- `/api/prs` (list of snapshotted PRs with latest job status) and `/api/prs/{n}` (snapshot detail).
- Errors in the contract's problem format. Untrusted PR text is returned as JSON strings, never as HTML.

**Acceptance:**

- OpenAPI contract test: every implemented operation's responses validate against `contracts/openapi.yaml` (status codes, schemas), and a test lists which contract paths are implemented so later WPs see the gap.
- SSE test: events arrive in order, reconnect with `Last-Event-ID` resumes without duplicates, the stream ends on a terminal status.
- Enqueue deduplication, cancel of a queued and of a running job (status stays CANCELLED), 404 for unknown ids.
- `SqliteFactsStoreTest extends FactsStoreContract` passes.
- A wiring test starts the context with fakes and enqueues a sync that runs through `SyncHandler` with a scripted process runner.
- Session token and loopback filters still apply to every new endpoint.

**Out of scope:** findings, diff, review-file, code and overlay endpoints (later WPs), `/api/jobs/{id}/trace`, `canary` and `replay-misses` (with WF-2), the MCP transport (APP-5), `bin/skeptic` (APP-6).

**Checks:** `CI=true ./gradlew :app:check`, `bin/check`, `bin/check-ownership APP-2`.

**Report:** what was built, deviations, contract change requests, follow-ups.
