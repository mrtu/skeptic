---
id: FIX-7
milestone: M1
depends: [FIX-1, FIX-3]
module: git
owns:
  - "modules/git/**"
  - "modules/mcp/**"
  - "modules/cli/src/*/java/dev/joao/skeptic/cli/internal/JdkProcessRunner*.java"
  - "modules/cli/src/test/**"
  - "modules/cli/README.md"
  - "modules/core/src/main/java/dev/joao/skeptic/core/git/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/model/RepoPath.java"
  - "modules/core/src/test/java/dev/joao/skeptic/core/model/**"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryGit.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/GitContract.java"
  - "contracts/mcp-tools.json"
sec: true
status: ready
---

**Goal:** fix the wave 3 review findings in `git`, `cli` and `mcp`.

**Read:** `docs/reviews/wave3-review-fable.md` (sections FIX-1, FIX-3, F2-3, X2), `docs/wp/FIX-1.md`, `docs/wp/FIX-3.md`, the READMEs of `git`, `cli`, `mcp`, DESIGN §8, §14, `CLAUDE.md`.

**Coordinator grants:** additive changes to `core.git` (for example a typed grep failure), `RepoPath` if you choose to allow backslashes (justify it), the two git test fixtures, `contracts/mcp-tools.json` text.

**Deliver (each with a test that fails before the fix):** F1-1 (one policy for paths git allows and `RepoPath` refuses: never fail a whole diff), F1-2 (parse `missing` answers by pattern, a one-space path case in `GitContract`), F1-3 and F3-1 (grep exits above 1 are a typed failure mapped to `invalid_pattern` or `unavailable`, drop `EreCheck`), F1-4 (force-kill surviving descendants after the grace, correct the Javadoc), F1-5 (a lower cap for `git diff` and a byte-bounded diff cache), F3-2 (diff timeouts and truncation map to `unavailable`, failures cached briefly), F3-3 (a stub for an oversized lone item), F3-4 (budget errors and top-level objects too), F3-5 (hint and finding caps counted in the sink or persisted, so a restart doesn't reset them: if the sink is FIX-9's, ask in your report and keep the mcp side), F3-6 (refuse Unicode line separators, bidi and zero-width characters in paths), F2-3 (`ci_log` says explicitly that excerpts are not recorded, and the contract text says so).

**Checks:** `CI=true ./gradlew :core:check :cli:check :git:check :mcp:check`, `bin/check`, `bin/check-ownership FIX-7`.
