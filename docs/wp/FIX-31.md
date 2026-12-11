---
id: FIX-31
milestone: UX
depends: []
module: workflows, frontend
owns:
  - "modules/workflows/src/main/java/dev/joao/skeptic/workflows/internal/sync/SnapshotParser.java"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/internal/sync/SnapshotParser*.java"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/sync/**"
  - "fixtures/workflows/sync/**"
  - "frontend/src/features/diff/components/DiffWorkspace.tsx"
  - "frontend/src/features/diff/components/DiffWorkspace.test.tsx"
  - "frontend/src/features/diff/components/FileDiff*.tsx"
  - "frontend/e2e/diff*.spec.ts"
  - "frontend/e2e/findings*.spec.ts"
sec: false
status: ready
---

**Goal:** two bugs the user found on PR 18381 in the installed app (2026-12-11).

1. **"This PR has no description" when it has one.** `SnapshotParser` builds `PrContext` with `body` hard-coded as `""` (line 110). The skill's `pr_context.sh --json` now prints `body` (user-approved skill change of 2026-12-11, with a backup). Read it with a bound (DESIGN's untrusted-text limits: keep it as text, cap it at 64 KiB in code points, and note when it is cut). Keep an absent `body` working, because older skill versions don't print it. Add a sync fixture with a body containing hostile text, bidi controls and `\r\n`. Test that it reaches `GET /api/prs/{n}` as given and stays bounded.
2. **"Its lines could not be shown in this diff." for findings whose lines are in the diff.**
   - **The case:** on 18381, W1's primary anchor is `polymon/common/ExecutionContext.java` 131–133, inside the hunk at head 128–137. S1 is `OpalToolErrors.java` 832–835, inside the hunk at head 808–907, in a file of about 900 lines.
   - **The cause:** `DiffWorkspace`'s reveal polls for the finding's view zone for `ZONE_WAIT_MS = 4000` and then reports a miss. On a large file or a cold Monaco chunk, the zone isn't there yet.
   - **The fix:** make a reveal wait for the file's editor to report that it has mounted and laid out its zones (an event or promise from `FileDiff`), not a fixed timeout. Keep a long safety timeout only for a genuinely missing zone. Also reveal lines in a collapsed unchanged region by expanding it.
   - **Tests:** a Vitest test with a slow-mounting editor that fails today. A Playwright test with a large file (900+ lines, a finding near the end, and a cold load) where selecting the finding scrolls to it and shows no "could not be shown" text.

**Read:** `CLAUDE.md`, `docs/UX.md`, `frontend/src/features/diff`, `features/workspace/PrWorkspace.tsx` (`onRevealMissed`), the sync code in `modules/workflows`, and `docs/DESIGN.md` on untrusted text. UI-8 may change `PrWorkspace.tsx` in parallel, so don't edit it.

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership FIX-31`.
