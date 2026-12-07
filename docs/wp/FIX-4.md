---
id: FIX-4
milestone: M1
depends: [AI-3, AI-4]
module: ai
owns:
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/stream/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/stream/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/runner/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/runner/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/canary/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/canary/**"
  - "modules/ai/src/*/resources/ai/canary/**"
  - "modules/ai/src/*/resources/ai/runner/**"
  - "modules/ai/src/test/resources/runner/**"
  - "modules/ai/README.md"
  - "fixtures/stream-json/**"
  - "fixtures/fake-claude/**"
  - "docs/wp/AI-4.md"
sec: true
status: ready
---

**Goal:** fix the confirmed findings of the Fable reviews in `ai`: the stream parser and assertions (wave 2a) and the runner and canary (wave 2b).

**Read:** `docs/reviews/wave2a-review-fable.md` (section AI-3), `docs/reviews/wave2b-review-fable.md` (sections AI-4 and X1, X3), `docs/wp/AI-3.md`, `docs/wp/AI-4.md`, `modules/ai/README.md`, `spikes/s4/REPORT.md`, DESIGN §5.5, §7.3-7.6, §14, `CLAUDE.md`.

**Deliver (each with a test that fails before the fix):**

- 2a A1: no recursion on blank lines (20,000 blank lines parse). 2a A2: cap line length with a bounded problem excerpt.
- 2a A3: start-up assertions take the expected built-in tool set and the exact `skeptic` MCP tool set, and fail on any difference or any other MCP server.
- 2a A5, A6, A7, A8: array `tool_result` content joined, an unknown block variant, odd-shaped values don't turn a valid line into "Invalid JSON", trace writer writes before indexing and takes bytes, fixtures README corrected.
- 2b A1 (high): no `system/init` means `ABORTED` with `NO_SYSTEM_INIT`, and an expansion that was required but never verified aborts too.
- 2b A2: `claude` runs in its own process group (or session), and the whole group is killed at the end of every run, so a double-forked process dies too. `ProcessRunner` can't do this today: if it needs a `cli` or `core.process` change, ask in your report and meanwhile use a wrapper that starts `claude` under `setsid`-like semantics available on macOS, through `ProcessRunner` argument arrays only. The test detaches a process and asserts it is dead after the run.
- 2b A3: positive control for the canary: before trusting zero hits, Skeptic runs the shim's probe itself and requires a hit, otherwise the pre-flight fails. Use `#!/bin/bash` where `/dev/tcp` is needed.
- 2b A4, A5, A6: snapshot reads through a `NOFOLLOW_LINKS` channel, re-check the decision after the process handle is stored, record skipped review files in the outcome.
- 2b A7: remove `canarySettle`, fix the Javadoc and the AI-4 brief's acceptance text.
- 2b A8, X3: deadlines through `Clock` where a test needs to drive them, no wall-clock bounds in tests.
- 2b A9: the pre-flight key hashes the settings template, the argv skeleton and the canary script.
- 2b X1: `ClaudeRunner.close()` stops every live run (process group killed), for the app to call on shutdown.
- 2a A4 is a live capture: record one cheap `skeptic`-connected trace through a test app with APP-5's `/mcp` (tag `live`) and add it to the manifest with no expected failures. Record its cost in your report.

**Out of scope:** WF-2's use of these (FIX-5 calls `close()` on shutdown).

**Checks:** `CI=true ./gradlew :ai:check`, `bin/check`, `bin/check-ownership FIX-4`.
