---
id: FIX-25
milestone: UX
depends: [UX-3, UX-5, UX-7, FIX-22]
module: app
owns:
  - "modules/app/src/**"
  - "modules/app/README.md"
  - "modules/jobs/**"
  - "modules/git/**"
  - "modules/index/**"
  - "modules/graph/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/nav/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/nav/**"
  - "modules/mcp/README.md"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/draft/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/draft/**"
  - "modules/findings/src/main/resources/db/findings/V1*__*.sql"
  - "modules/findings/src/test/resources/draft/**"
  - "modules/findings/src/main/java/dev/joao/skeptic/findings/FindingsModule.java"
  - "modules/reviewfile/src/*/java/dev/joao/skeptic/reviewfile/internal/ReviewFileParserImpl.java"
  - "modules/reviewfile/src/test/java/dev/joao/skeptic/reviewfile/parse/**"
  - "contracts/openapi.yaml"
  - "contracts/mcp-tools.json"
  - "fixtures/app/**"
  - "fixtures/findings/draft/**"
sec: true
status: ready
---

**Goal:** the app, jobs, draft and code-side findings of `docs/reviews/waveUXa-review-fable.md`, plus UX-7's two requests, before UX-9 and UX-10 build on them.

**Read:** that review (sections FIX-22 backend, UX-3, UX-5, Cross-cutting X-1 and X-3), the UX-3, UX-5 and UX-7 briefs, `docs/UX.md` §2-§5, the `app`, `jobs`, `findings` READMEs, DESIGN §7.6, §11, §13, §14, `contracts/openapi.yaml`, `CLAUDE.md`. FIX-24 (workflows, review-file editing, export) and FIX-26 (analyse, overlay) run in parallel. FIX-24 may report app changes for you: the coordinator forwards them.

**Deliver (each with a failing test first):**
- **UX-3:** UX3-1 (high: a REVIEW enqueued without `head` pairs with the entry it wrote, so record the pinned head on the job), UX3-2 and UX3-3 (medium: `next` never offers a dead end, knows a stopped review, a lint-failing file, a review with no finding id, and keeps the verdict when the head moves), UX3-4 (medium: history pairing by recorded identity, not kind, day and order: record which log entry a job wrote where possible), UX3-5, UX3-6.
- **UX-5:** UX5-1 (a draft moved to the new head re-maps or flags its line numbers), UX5-2 (a draft says when the review it came from changed, and offers to refresh), UX5-3 (an edited body still shows what a re-review added to the summary, `changed` is filled), UX5-4 (pending human-pass decisions appear in the draft), UX5-5 to UX5-8. Contract changes in `ReviewDraft` as needed.
- **X-1:** serve `GET /api/jobs/{id}/trace` (a step's input and result by byte offsets, 4 KB cap) with UX-4's cleaning and path rules: never thinking, `system/init`, the addendum or anything UX §4 lists as never shown. Serve `/api/jobs/{id}/canary` if the contract has it, else report.
- **UX-7 requests:** `Meta` gains `reviewModels`, `reviewEfforts` and `reviewBudgetUsd` from the app's configuration.
- **F22 (index, graph, mcp, app parts)** and **UX4 items needing `JobsController`** (FIX-24 reports them).
- **X-3:** the doc and contract drift the review lists for app and the contract.

**Acceptance:** each item has a test that fails without the fix. Contract tests green. `bin/build-slot bin/check` green.

**Checks:** `bin/build-slot ./gradlew :app:check :jobs:check :git:check :index:check :graph:check :mcp:check :findings:check`, `bin/build-slot bin/check`, `bin/check-ownership FIX-25`.
