---
id: AI-1
milestone: M1
depends: [FND-3]
module: ai
owns:
  - "modules/ai/README.md"
  - "modules/ai/build.gradle.kts"
  - "modules/ai/src/main/java/dev/joao/skeptic/ai/package-info.java"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/replay/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/replay/**"
  - "modules/ai/src/*/resources/ai/replay/**"
  - "modules/ai/src/test/resources/replay/**"
sec: true
status: ready
---

**Goal:** record the skill's `gh` and `linear` calls during sync, refusing anything that is not a read, and replay them inside the offline sandbox with a POSIX `sh` shim, so the headless review sees exactly what a manual run would have seen.

**Read:** `contracts/replay-format.md` (the spec, read it in full), `contracts/replay-cases.json`, DESIGN §6.1 (step 3), §7.2, §7.4 (canary), §14, §15, IMPLEMENTATION §2-5 and §8, `modules/ai/README.md`, `modules/cli/README.md` and `AllowListValidator` in `modules/cli` (for reference only, `ai` must not depend on `cli`), `CLAUDE.md`. Read `~/.claude-optz/skills/code-review/scripts/pr_context.sh` in place to see the real calls. Never copy it.

**Consumes (do not edit):** `core.process` (`ProcessRunner`, `ProcessSpec`), `Clock`, `contracts/replay-format.md`, `contracts/replay-cases.json`. AI-2's `rundir` package (read only, you may call its public API).

**Fakes:** `ScriptedProcessRunner`. Shim tests run `/bin/sh` on generated files in a temporary directory, through a real `ProcessRunner` from `testImplementation(project(":cli"))`.

**Deliver:**

- An allow list in `ai` matching the format's rules: parse GraphQL query text (strip comments and string literals) rather than regex the raw value, refuse `mutation` and `subscription`, `@` values, `--hostname`, `--input`, `-X` other than GET, `--web`, write verbs.
- The recorder: a generated PATH executable for `gh` and `linear` that passes allowed calls to the real CLI (absolute path injected), stores records as the format defines (`key`, `dupIndex`, text, b64 or blob bodies at 64 KiB), and refuses the rest with the exact message and a `refused: true` record. Decide whether the recorder is a `sh` script calling back into Java or a Java entry point, and justify it in your report. Either way the allow list is enforced in Java-tested code.
- The replay shim in POSIX `sh` with `shasum -a 256`: canary connect attempt, `gh auth status` stub, key lookup by line scan, exact bytes out, recorded exit code, duplicate handling via `dupIndex`, miss message and append to `work/tmp/replay-misses.jsonl`. No `jq`, no Python, no writes under `control/`.
- `ReplayRecords` writer and reader in Java, used by tests and by WF-1 later.
- Add AI-2's `rundir` notes to `modules/ai/README.md` (see the AI-2 row in `docs/WORK.md`).

**Acceptance:**

- Every `allowed` case in `contracts/replay-cases.json` passes the allow list and every `refused` case is refused (19 and 44 today). The test asserts the counts read from the file, not literals.
- Record then replay round trip: for a scripted fake `gh` that prints fixed bytes (including non-UTF-8 and a body over 64 KiB), the shim reproduces stdout, stderr and exit code byte for byte. Duplicate calls replay in order.
- Shim hostile cases: argv with spaces, quotes, newlines, `$()`, globs and a leading `-` are hashed as data and never executed. A missing key gives the miss message and record.
- A `skill`-tagged test runs `pr_context.sh <N> --markdown` without `--fixture` (which turns fetching off and would record nothing). The "real" `gh` behind the recorder is a test script serving `fixtures/gh` payloads. Then it runs the same command against the shim only, and the outputs must be identical. Assert the recording is non-empty.
- Write calls are refused while recording and never reach the real CLI.

**Out of scope:** running sync (WF-1), the canary listener (AI-4), run directory layout (AI-2).

**Checks:** `CI=true ./gradlew :ai:check`, `CI=true ./gradlew :ai:skillTest`, `bin/check`, `bin/check-ownership AI-1`.

**Report:** what was built, deviations from the design, contract change requests, follow-ups.
