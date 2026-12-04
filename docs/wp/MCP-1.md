---
id: MCP-1
milestone: M1
depends: [FND-3]
module: mcp
owns:
  - "modules/mcp/README.md"
  - "modules/mcp/build.gradle.kts"
  - "modules/mcp/src/main/java/dev/joao/skeptic/mcp/package-info.java"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/read/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/auth/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/read/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/auth/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/schema/**"
  - "modules/mcp/src/test/resources/read/**"
sec: true
status: ready
---

**Goal:** the MCP read tools the review agent calls on demand, scoped by a per-job token to one PR and its pinned commits, with output trimmed to a budget. Transport-free: `app` (APP-5) puts them behind `/mcp`.

**Read:** DESIGN §8 and §8.1, §6.1, §6.7, §7.5, §14, §15, `contracts/mcp-tools.json` (the schemas, read in full) and `contracts/validate-mcp-schemas.js`, `spikes/s3/REPORT.md` (how tools are listed and called), IMPLEMENTATION §2-5 and §8, `modules/mcp/README.md`, `CLAUDE.md`.

**Consumes (do not edit):** `core.pr` (`PrSnapshots`, `PrSnapshot`, `CiCheck`, `ReviewThread`), `core.git` (`GitObjects`: `blob`, `grep`, `log`, `blame` as present), `core.facts` (`FactsStore`, `FactsPack`), `core.finding` (`ReviewScope`), `core.model`, `Clock`, `contracts/mcp-tools.json`. If a tool needs a port method that does not exist, stub the tool with a clear "not available" result and ask in your report.

**Fakes:** `InMemoryPrSnapshots`, `InMemoryGit`, `InMemoryFactsStore`, `MutableClock` from `testFixtures(project(":core"))`.

**Deliver:**

- **Tokens** (`mcp.auth`): issue a random 256-bit bearer token per job bound to a `ReviewScope` (PR, head, base, merge-base, job ID) with an expiry, look it up in constant time, revoke on job end. Store hashes, not tokens.
- **A tool registry** (`mcp.read`): name, the input and output schema from `contracts/mcp-tools.json`, and a handler `(scope, JSON args) -> JSON result`. Arguments validated against the schema before the handler runs. A schema error is a tool error the agent can read, never an exception.
- **Read tools:** `github_pr`, `github_threads`, `github_checks`, `linear_issue`, `ci_log` from the sync snapshot. `source(path, side, from, to)` and `grep(pattern, side, pathGlob)` at the scope's base or head only, never another commit. `facts(kind?)` from the facts store. `history(path, side)` from git log and blame at the commit. Every path argument is normalised and refused if it escapes the repository.
- **Trimming:** each result fits a configurable size budget, cut at line boundaries with a marker saying what was cut and how to ask for more (range, kind).
- **Untrusted text** from the PR, threads or CI logs is returned as data fields, never concatenated into instruction-like text.

**Acceptance:**

- Schema conformance: every tool's real output for fixture data validates against its output schema in `contracts/mcp-tools.json`, in a test that iterates the tools in the file that MCP-1 owns.
- A token for PR A cannot read PR B, or a commit outside its scope. An expired or revoked token is refused. Tokens are not logged.
- `source` and `grep` refuse `..`, absolute paths and option-like patterns.
- Trimming tests at the budget edge.

**Out of scope:** the HTTP transport (APP-5), submission tools (MCP-2), index tools (`symbol`, `callers` and the rest, M3), `plan` and `unit` (M2).

**Checks:** `CI=true ./gradlew :mcp:check`, `bin/check`, `bin/check-ownership MCP-1`.

**Report:** what was built, missing port methods, deviations, contract change requests, follow-ups.
