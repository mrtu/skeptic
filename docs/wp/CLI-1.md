---
id: CLI-1
milestone: M1
depends: []
module: cli
owns:
  - "modules/cli/**"
sec: true
status: ready
---

**Goal:** the only way Skeptic starts processes: a `ProcessRunner` that is argv-only, bounded and kills whole process trees, plus read-only `gh` and `linear` wrappers and the pre-flight checks.

**Read:** DESIGN §4, §14, §15, IMPLEMENTATION §2-5 and §8, `contracts/replay-format.md` (allow list rules), `contracts/replay-cases.json`, `modules/cli/README.md`, `CLAUDE.md`.

**Consumes (do not edit):** `core.process` (`ProcessRunner`, `ProcessSpec`, `ProcessResult`, `RunningProcess`), `ProcessRunnerContract`, `contracts/replay-cases.json`, `Clock`.

**Fakes:** `ScriptedProcessRunner` for the `gh` and `linear` wrapper tests.

**Deliver:**

- `JdkProcessRunner` implementing `ProcessRunner`: argv only, no shell, no `~` expansion, clean environment when the spec asks, stdin from `/dev/null` unless the spec gives a stdin stream, timeouts, output to a file above a size threshold or when the spec asks, `terminate` with SIGTERM then SIGKILL after a grace period over the whole tree (`ProcessHandle.descendants()`, macOS has no `setsid`).
- `GitHubCli` and `LinearCli` with typed read verbs used by sync (PR view, files, checks, threads via GraphQL query, issue view). Allow lists that accept every `allowed` case and refuse every `refused` case in `contracts/replay-cases.json`: `gh pr review`, any `-X`/`--method` other than GET, GraphQL mutations (parse the query text, don't regex for "mutation"), `@file` values, `--hostname`, paths outside `graphql` and `repos/`, `linear issue update` and other writes.
- `Preflight`: `gh auth status`, `linear` presence, ADC presence by running `gcloud auth application-default print-access-token` exit code only (never read credential files), `claude --version` against a minimum, each as a typed result.

**Acceptance:**

- `JdkProcessRunnerTest extends ProcessRunnerContract` passes.
- Kill leaves no orphan children: a test spawns `sh -c 'sleep 300 & sleep 300 & wait'`, terminates, and checks no descendant survives.
- Allow-list conformance test over every case in `contracts/replay-cases.json`.
- Timeouts and large output tested with small local commands only. No test needs the network, `gh` or `claude`.

**Out of scope:** the replay recorder and shims (AI-1, which mirrors your allow list through the shared cases file).

**Checks:** `CI=true ./gradlew :cli:check`, `bin/check`, `bin/check-ownership CLI-1`.

**Report:** what was built, deviations from the design, contract change requests, follow-ups.
