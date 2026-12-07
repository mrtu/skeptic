---
id: FIX-8
milestone: M1
depends: [FIX-2, FIX-4]
module: ai
owns:
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/runner/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/runner/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/canary/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/canary/**"
  - "modules/ai/src/*/resources/ai/canary/**"
  - "modules/ai/src/main/resources/ai/replay/shim.sh"
  - "modules/ai/src/test/java/dev/joao/skeptic/ai/internal/replay/**"
  - "modules/ai/src/test/resources/runner/**"
  - "modules/ai/README.md"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/sync/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/sync/**"
  - "modules/workflows/src/test/resources/sync/**"
  - "fixtures/fake-claude/**"
  - "contracts/replay-format.md"
sec: true
status: ready
---

**Goal:** fix the wave 3 review findings in the runner, canary, replay shim and sync.

**Read:** `docs/reviews/wave3-review-fable.md` (sections FIX-2, FIX-4, and the security core), `docs/wp/FIX-2.md`, `docs/wp/FIX-4.md`, `modules/ai/README.md`, `modules/workflows/README.md`, DESIGN §5.5, §6.1, §7.3-7.6, §14, `CLAUDE.md`.

**Deliver (each with a test that fails before the fix):**

- F4-1: kill every process group seen among descendants, and then any process left under the run root (cwd or arguments, for example through `ps`/`lsof` via `ProcessRunner`). Test with a fake that runs `setsid` and double-forks. Add a `live` test that does the same through real `claude` (record its cost).
- F4-2: `claude` must die if the JVM dies without `close()`: a watchdog in the wrapper holding a pipe from the JVM that kills the group on end of file. Test by killing the parent of the wrapper in a test.
- F4-3: one monotonic deadline for `maxDuration` (or document the sleep behaviour and choose), F4-4: `#!/bin/bash` in `shim.sh` (or the resolved `sh` in the pre-flight key), F4-5: snapshot through a secure directory stream or a real-path check, F4-6: `LAUNCH_FAILED` when `claude` can't be executed. 2b A7: remove `canarySettle` and the five-argument `RunnerOptions` constructor (update callers in `app` and `workflows` tests only by asking FIX-10 and FIX-9 in your report if they are not yours).
- F2-1: fetch the previous head separately and tolerate its failure, record `rebase_check.sh` exit 2 as "unreachable" instead of failing sync. F2-4: log replays past the last duplicate to `work/tmp/replay-repeats.jsonl` (update `contracts/replay-format.md`).

**Checks:** `CI=true ./gradlew :ai:check :workflows:check`, `CI=true ./gradlew :workflows:skillTest`, `bin/check`, `bin/check-ownership FIX-8`.
