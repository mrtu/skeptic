---
id: FIX-3
milestone: M1
depends: [MCP-1, MCP-2]
module: mcp
owns:
  - "modules/mcp/**"
  - "contracts/mcp-tools.json"
sec: true
status: ready
---

**Goal:** fix the confirmed findings of the Fable reviews in `mcp` (read tools from wave 2a, submission tools from wave 2b).

**Read:** `docs/reviews/wave2a-review-fable.md` (section MCP-1), `docs/reviews/wave2b-review-fable.md` (section MCP-2), `docs/wp/MCP-1.md`, `docs/wp/MCP-2.md`, `modules/mcp/README.md`, DESIGN §8, §14, `CLAUDE.md`.

**Coordinator grant:** you may edit `contracts/mcp-tools.json` for the length limits (wave 2b M4) and the schema fixes (wave 2a M4). Keep the change additive where possible and list it in your report for the contract change log.

**Deliver (each with a test that fails before the fix):**

- 2a M1: refuse blobs over the limit before reading them (FIX-1 adds a blob size lookup to `GitObjects`: if it hasn't merged when you start, code against the port shape in its brief behind a small adapter and rebase later), stop `grep` at the limit (FIX-1 adds `--max-count`).
- 2a M2: `ToolRegistryImpl.call` never throws: any handler exception becomes `internal_error` with no exception text.
- 2a M3: one byte budget applied to every tool's output (configurable), long lines cut with a marker. The README matches.
- 2a M4: the conformance test asserts success for every tool except documented stubs, with fixtures that have threads with and without a path, a stack, CI checks and payloads. Fix `github_threads` and `facts` to meet the output schemas (or change the schema, see grant).
- 2a M5: CI status comparisons are case-insensitive, with a cross-module fixture in the real `pr_context.sh` shape.
- 2a M6: no fallback to the latest head: `not_found` when the pinned head has no snapshot or facts.
- 2a M7: `ci_log` truncation flag, phantom last line and out-of-range `from` in `source`, invalid regex reported as an error in `grep`, `github_checks` fields.
- 2b M1: cache the PR diff per (base, head) for the submission tools.
- 2b M2: reject control characters in paths with a fix-it message, catch only around the diff, quote paths in messages.
- 2b M3: check `overlay_learn` files exist. Document that symbol-only flow steps are not resolved until a symbol port exists.
- 2b M4: `maxLength` on every stored string in the contract, and a per-job cap on hints.
- Share one contract loader between `ReadTools` and `SubmitTools` (MCP-2 follow-up).

**Out of scope:** the HTTP transport (APP-5), git internals (FIX-1).

**Checks:** `CI=true ./gradlew :mcp:check :app:check`, `bin/check`, `bin/check-ownership FIX-3`.
