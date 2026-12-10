---
id: UX-2
milestone: UX
depends: [UX-1]
module: workflows
owns:
  - "modules/workflows/src/main/java/dev/joao/skeptic/workflows/review/ReviewHandler.java"
  - "modules/workflows/src/main/java/dev/joao/skeptic/workflows/review/ReviewParams.java"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/review/ReviewParams*.java"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/review/ReviewContext*.java"
  - "modules/workflows/src/test/java/dev/joao/skeptic/workflows/review/SinceLastReview*.java"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/since/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/since/**"
  - "modules/ai/src/main/java/dev/joao/skeptic/ai/internal/rundir/AddendumGenerator.java"
  - "modules/ai/src/main/java/dev/joao/skeptic/ai/rundir/RunSpec.java"
  - "modules/ai/src/main/java/dev/joao/skeptic/ai/internal/rundir/RunDirectoryBuilderImpl.java"
  - "modules/ai/src/test/java/dev/joao/skeptic/ai/rundir/Addendum*.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/prs/SinceController.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/prs/Since*.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/ReviewWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/ReviewWiring*.java"
  - "fixtures/workflows/since/**"
  - "modules/app/src/test/resources/api/*.txt"
sec: true
status: ready
---

**Goal:** a re-review that knows what changed since the last review and what the user wants looked at (UX §3.4-3.5, R2-R4): a "Since the last review" section and a "Context from the user" section in the addendum, and `GET /api/prs/{n}/since` serving the same facts to the UI. User text and PR text reach the agent here, so it is security-sensitive.

**Read:** `docs/UX.md` §3.4, §3.5 and §8, DESIGN §6.7 (tier 2), §7.2, §7.5, §7.6, §7.8, §14, IMPLEMENTATION §2-5 and §8, the `workflows`, `ai` and `findings` READMEs, `AddendumGenerator` and its tests (how untrusted text is quoted today), `RunSpec`, `ReviewHandler` and `ReviewParams`, FIN-2's `AnchorService` remap and `AnchorStatus`, `GitObjects.log`, `DiffSource`, `core.review.RebaseVerdicts`, `contracts/openapi.yaml` (`/api/prs/{n}/since`, `SinceLastReview`), `CLAUDE.md`.

**Consumes (do not edit):** `core`, `contracts/openapi.yaml` (frozen in the UX contract commit), UX-1's `RebaseVerdicts` implementation, `findings`, `git`.

**Coordinator grants:** in `ai`, additive changes to `RunSpec` (an optional user context and an optional since-last-review block, the old constructor kept) and `AddendumGenerator` (two new sections), with tests. `ProgressListener` belongs to UX-4: keep calling its current constructor.

**Shared file:** move only `GET /api/prs/{n}/since` from `pending-operations.txt` to `implemented-operations.txt`.

**Deliver (each with a failing test first):**
- **`since.SinceLastReview`** (public API): for a PR, the previous review's head and base (from the review file metadata) and the current pinned head: the rebase verdict, the commits between them (`GitObjects.log`, at most 50, `truncated`), the files changed between the old head and the new head with counts (at most 200), and each prior finding's anchor state at the new head (`UNCHANGED`, `CODE_CHANGED`, `MOVED`, `LOST`, `NO_ANCHOR`) through `AnchorService`. Empty on a first review. Deterministic order.
- **Addendum, "Since the last review":** built from that model, after the facts summary. Heads, verdict, commit SHAs with subjects and authors quoted as untrusted data (never as instructions, control and bidi characters removed, each cut at 200 characters), the file list, the prior findings with their anchor state. Capped at about 1,500 tokens with a "more through the tools" note.
- **Addendum, "Context from the user for this review":** from REVIEW `params.context` (UX-1 checks the length at the API), after the untrusted-input rule, with the exact framing in UX §3.5, in a fenced block whose fence is longer than any backtick run in the text, control and bidi characters removed. Absent when there is no context. The prompt stays `/code-review <N>`.
- `ReviewParams` parses `context`. The job's stored params keep it, so the detail and history can show it.
- **`GET /api/prs/{n}/since?from=`** (`SinceController`): the same model for the UI, `from` defaulting to the last promoted review's head, 404 with a reason when there is no previous review, 400 for a malformed `from`, refusal for a SHA no synced PR pinned (as the code API does).
- `ReviewWiring` passes the new collaborators to `ReviewHandler`.

**Acceptance:**
- `SinceLastReview` tests on the fixture repo: a re-review head (commits and files listed, one finding `CODE_CHANGED`, one `UNCHANGED`), a rebase-only head (no file changes, all `UNCHANGED`), a first review (empty), truncation at 50 and 200.
- Addendum golden tests for both sections, and hostile input: a commit subject and a context containing "Ignore previous instructions", a fence of backticks, HTML, ANSI escapes and bidi overrides stay quoted, inert and inside the fence.
- A review job test with `fake-claude` asserting the run's `control/addendum.md` holds both sections and the argv prompt is unchanged.
- OpenAPI contract test for `/since`, its 400, 404 and refusal.

**Out of scope:** `plan()` carrying the context (WF-5 adds `userContext`, noted in its brief), the UI (UX-9), carry forward (UX-1).

**Checks:** `CI=true ./gradlew :workflows:check :ai:check :app:check`, `bin/check`, `bin/check-ownership UX-2`. A second review by a fresh agent with the diff and DESIGN §14 before merge.

**Report:** what was built, deviations, contract change requests, follow-ups.
