---
id: AI-9
milestone: M4
depends: [ANA-2, WF-5, THR-3, THR-4, APP-8]
module: workflows, mcp, app
owns:
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/explain/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/explain/**"
  - "modules/workflows/src/main/resources/db/workflows/V021__*.sql"
  - "modules/workflows/src/test/resources/explain/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/explain/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/explain/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/explain/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/ExplainWiring.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/ExplainWiring*.java"
  - "modules/app/src/test/resources/api/*.txt"
  - "modules/core/src/main/java/dev/joao/skeptic/core/job/JobType.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/JobsWiring.java"
  - "modules/jobs/src/main/java/dev/joao/skeptic/jobs/JobQueue.java"
  - "modules/jobs/src/main/java/dev/joao/skeptic/jobs/internal/JobQueueImpl.java"
  - "modules/jobs/src/test/java/dev/joao/skeptic/jobs/**/JobQueue*Test.java"
  - "modules/jobs/src/test/java/dev/joao/skeptic/jobs/**/*Explain*Test.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/config/SkepticProperties.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/MetaController.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/Meta*Test.java"
  - "frontend/src/features/jobs/format.ts"
  - "modules/app/src/test/java/dev/joao/skeptic/app/wiring/JobsWiring*.java"
  - "fixtures/workflows/explain/**"
  - "fixtures/app/explain-claude/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/auth/**"
  - "modules/mcp/src/test/java/dev/joao/skeptic/mcp/auth/**"
  - "modules/mcp/src/main/java/dev/joao/skeptic/mcp/internal/auth/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/mcp/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/**"
  - "modules/ai/src/main/resources/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/jobs/JobsController.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/jobs/JobsExplainRefusalTest.java"
  - "contracts/openapi.yaml"
  - "contracts/mcp-tools.json"
  - "contracts/CHANGELOG.md"
  - "frontend/src/mocks/explain.ts"
sec: true
status: ready
---

**Goal:** the Explain job of `docs/design/explain-mode.md` §7 and §7.1, which the user decided. It is an on-demand agent explanation of a PR's impacted flows: one paragraph for each story, then one or two sentences for each stage, saying what the stage does in the flow and what the PR changes there.

**Read:**
- `CLAUDE.md`
- `docs/design/explain-mode.md` in full, with both Decisions sections and §7.1
- ANA-2's stories (`core.plan.Story`, `StoryNode`, the `analyse` README)
- WF-5's `StoredPlans`
- THR-3's finding-scoped ask in `modules/mcp` and `modules/ai`: tokens, read-only tools, the registry per scope. Model the explain scope on it.
- THR-4's `AskHandler`: prepare, run and seal, the budget, sleep-aware timeouts, system outcomes in fixed words. Model the job on it.
- APP-8's units endpoint
- DESIGN §7 and §14

**The user's decisions (§7.1):**
- It runs for the whole PR, only when the user asks. It is never automatic.
- Medium effort by default, with a $5 default cap per run. Both can be changed in settings (`skeptic.explain.*`) and are served in `Meta`.
- A new push marks it out of date, and so does a change of the overlay commit for any module the stories touch. The answer says which.
- The user regenerates it with a click.
- The agent may only read: Skeptic's index for this PR (callers, definition, symbol text) through a scope token. No shell, no clone, no writes, no GitHub, and no way to change findings or the overlay. Its only output is the explanation.

**Deliver (each with a failing test first):**
- **Job type `EXPLAIN`** (`JobType`, in the ask lane or a lane of its own, one per PR at a time). The handler:
  - pins the head and the plan
  - checks the gate and the budget (the lesser of the explain cap and the PR's remaining cap)
  - issues an explain-scoped token, builds the context files, runs `claude`, and seals
- **Context:**
  - the stories' trees: symbol ids, signatures, and the changed hunks inside each story's symbols
  - the overlay entries for those symbols, when OVL-3's reader has them
  - the review's findings and hints on each story
  - all of it bounded and quoted as untrusted text
- **MCP:** one submit tool, `submit_explanation`, taking `flowSummary` and `stageNotes` keyed by story id and symbol id. A note for a symbol outside its story is dropped and counted. Text is bounded.
  - Read tools: THR-3's navigation set, scoped to the PR.
  - Declare everything in `mcp-tools.json`.
- **Storage:** V021 `explanation` keyed by PR, head and plan. It records the stories' overlay commits, so "out of date because of the overlay" can be detected, plus the cost and the outcome. Older explanations are kept.
- **API:**
  - `POST /api/prs/{n}/explain` (refusals: gate, budget, running, `PLAN_NOT_FOUND`)
  - `GET /api/prs/{n}/explain`: the latest, with `outOfDate` (`HEAD_CHANGED`, `OVERLAY_CHANGED`), the cost and the job
  - additive in `openapi.yaml`, with a CHANGELOG row
- **Mock:** `frontend/src/mocks/explain.ts` sends exactly what the app sends, for UI-9.
- **Security tests with a scripted fake claude** (`fixtures/app/explain-claude`):
  - injection in PR text or a finding cannot write, run a shell, reach another PR, or exceed the cap
  - the tool list has no Bash, Edit or Write
  - a replayed token is refused
  - a sleep doesn't count against the timeout

**Checks:** `bin/build-slot bin/check`, `bin/check-ownership AI-9`.

**Coordinator grant (2026-12-11):** `mcp.auth`, `app/mcp` and `ai`, for an explain token kind, routing at `/mcp`, and a read-only run kind. Generalise rather than copy. A read-only "context run" (workspace, prompt and addendum per kind, settings) serves both ASK and EXPLAIN. The ask's behaviour, prompts and tests stay as they are: every existing `ai`, `mcp` and app ask test passes unchanged. Any test you have to change is named in your report with the reason.
