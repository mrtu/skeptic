---
id: APP-6
milestone: M1
depends: [APP-2]
module: app
owns:
  - "bin/skeptic"
  - "ops/**"
  - "modules/app/src/test/java/dev/joao/skeptic/app/cli/**"
  - "modules/app/src/test/resources/cli/**"
  - "fixtures/cli/**"
sec: false
status: ready
---

**Goal:** `bin/skeptic`, the command line for the running app, and the launchd setup that keeps the app running on the user's Mac.

**Read:** DESIGN §5, §13, §14, IMPLEMENTATION §2-5 and §8, `contracts/openapi.yaml` (`/api/session`, `/api/jobs*`, `/api/prs*`), `modules/app/README.md`, `docs/DEVELOPMENT.md`, `CLAUDE.md`.

**Consumes (do not edit):** the HTTP API as served by APP-2 (session token from `/api/session`, `X-Skeptic-Session` on state-changing requests, SSE at `/api/jobs/{id}/events`). Ask the coordinator for API changes.

**Deliver:**

- `bin/skeptic` (POSIX sh or bash, with `curl` and `jq` only, or a small Python 3 script with no third-party packages, your choice, justify it in the report):
  - `skeptic review <N> [--effort low|medium|high|xhigh] [--wait]`: enqueues a sync then a review for PR N, prints the job ids. With `--wait`, streams progress from SSE (one line per event, no ANSI unless a TTY) and prints the final review file path, exit code 0 on `succeeded`, 2 on `needs-attention`, 1 otherwise. Until WF-2 lands, the API refuses REVIEW jobs: the script reports that clearly.
  - `skeptic sync <N> [--wait]`, `skeptic jobs [--pr N]`, `skeptic cancel <job>`, `skeptic status` (app reachable, version from `/api/meta`).
  - Reads the port from `~/.skeptic/config` or `SKEPTIC_PORT`, talks only to `127.0.0.1`. Untrusted strings from the API (PR titles, event summaries) are printed with control characters stripped.
- `ops/`: a launchd plist template (`dev.joao.skeptic.plist`), `ops/install.sh` and `ops/uninstall.sh` (build the boot jar, install under `~/.skeptic/app`, load the agent, log to `~/.skeptic/logs`), idempotent, no `sudo`. The recorder wrappers need a plain classpath for `dev.joao.skeptic.app.RecorderMain`: make the install set `skeptic.sync.recorder-classpath` so it works from the boot jar (APP-2 follow-up), and test that the generated wrapper can start the class.

**Acceptance:**

- CLI tests against a test app (a Spring Boot test with fakes, or a stub HTTP server driven from JUnit): enqueue and print ids, `--wait` streams events and maps final statuses to exit codes, session token sent on POSTs, a non-loopback host refused by the script, control characters stripped from output.
- `ops/install.sh --dry-run` prints what it would do and touches nothing, tested. A manual install check is described step by step in `ops/README.md` (the coordinator runs it).

**Out of scope:** the review handler (WF-2), UI, poller.

**Checks:** `CI=true ./gradlew :app:check`, `bin/check`, `bin/check-ownership APP-6`.

**Report:** what was built, the language choice, deviations, contract change requests, follow-ups.
