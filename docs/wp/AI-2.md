---
id: AI-2
milestone: M1
depends: [FND-3, S4]
module: ai
owns:
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/rundir/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/rundir/**"
  - "modules/ai/src/*/resources/ai/rundir/**"
  - "modules/ai/src/test/resources/rundir/**"
sec: true
status: ready
---

**Goal:** build the per-run directory a headless review runs in: settings, MCP config, skill copy and addendum, exactly as DESIGN §7.2-7.5 describe after the S4 amendments, so AI-4 only has to launch `claude` against it.

**Read:** DESIGN §7.1-7.5, §6.7 (facts summary), §14, IMPLEMENTATION §2-5 and §8, `spikes/s4/REPORT.md`, `spikes/s3/REPORT.md` (bearer header shape), `modules/ai/README.md`, `CLAUDE.md`.

**Consumes (do not edit):** `GitObjects` (project CLAUDE.md files at the merge-base), `core.facts` (`FactsPack`), `contracts/claude-settings.schema.json`, `contracts/mcp-tools.json` (tool names and feature keys), `UlidGenerator`, `Clock`.

**Fakes:** `InMemoryGit`, `MutableClock` from `testFixtures(project(":core"))`.

**Deliver:**

- Public API in `dev.joao.skeptic.ai.rundir`: `RunDirectoryBuilder` taking a `RunSpec` record (PR, head, merge-base, run root, skill source dir, MCP URL and token, enabled feature keys, facts summary text, effort) and returning a `RunDirectory` record with every absolute path AI-4 needs (repo, work, config, control, settings file, mcp.json, CLAUDE_CONFIG_DIR, reviews dir).
- Settings template per DESIGN §7.4 as amended by S4: sandbox on, `allowRead` list, scoped `Read/Glob/Grep` allows on `//<run>/repo/**`, `//<run>/work/**`, `//<run>/config/skills/**`, targeted denies (never a deny covering all of `~`, because run dirs live under `~/.skeptic/runs`), `blockWritesOutsideWorkingDirectories`, no `blockReadsOutsideWorkingDirectories`.
- Validation of the generated settings against `contracts/claude-settings.schema.json` with `json-schema-validator`. An invalid file is a `RunDirectoryResult.Invalid` with reasons, never a launch.
- `mcp.json` with the `mcpServers` wrapper, HTTP transport, bearer token in the `Authorization` header (S3).
- Skill copy from the configured source dir into `<run>/config/skills/code-review`, with the SHA-256 of the copy (stable order over files) on `RunDirectory`.
- Addendum generator (DESIGN §7.5): project CLAUDE.md files read from the merge-base through `GitObjects` (never the working tree), the Writing Style section, a section per MCP tool whose feature key is enabled (names from `mcp-tools.json`), and the facts summary inside a clearly fenced block marked as data, not instructions.
- Run directory permissions: config read only to the agent, `work/` writable.

**Acceptance:**

- Golden tests of every generated file for a fixed spec (paths normalised in the golden).
- An invalid settings template stops the build with reasons.
- Every path in settings, `mcp.json` and the result is absolute. No `~`.
- A run root under a fake home (`<tmp>/home/.skeptic/runs/<id>`) is not covered by any deny rule (test).
- Tool sections appear only for enabled feature keys. A hostile facts summary (closing fences, "ignore previous instructions") stays inside the data block.
- Tests use a fixture skill dir under `modules/ai/src/test/resources/rundir/`. A `skill`-tagged test copies the real skill read only.

**Out of scope:** argv and env of the `claude` call and launching (AI-4), replay shims (AI-1), stream parsing (AI-3). Do not edit `modules/ai/README.md` or `build.gradle.kts` (AI-1 owns them). Put README text for your package in the report.

**Checks:** `CI=true ./gradlew :ai:check`, `bin/check`, `bin/check-ownership AI-2`.

**Report:** what was built, deviations from the design, contract change requests, README text, follow-ups.
