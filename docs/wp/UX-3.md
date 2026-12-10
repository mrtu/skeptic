---
id: UX-3
milestone: UX
depends: [FIX-22]
module: app
owns:
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/prs/PrsController.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/prs/PrHeads.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/prs/ReviewStatus*.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/prs/ReviewHistory*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/prs/PrsApiTest.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/prs/PrHeadsTest.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/prs/ReviewStatus*.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/prs/ReviewHistory*.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/code/TreeController.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/code/Tree*.java"
  - "modules/app/src/main/java/dev/joao/skeptic/app/api/MetaController.java"
  - "modules/app/src/test/java/dev/joao/skeptic/app/api/Meta*.java"
  - "modules/git/**"
  - "modules/core/src/main/java/dev/joao/skeptic/core/git/GitObjects.java"
  - "modules/core/src/main/java/dev/joao/skeptic/core/git/TreeEntry.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/InMemoryGit.java"
  - "modules/core/src/testFixtures/java/dev/joao/skeptic/core/testing/GitContract.java"
  - "fixtures/app/review-status/**"
  - "modules/app/src/test/resources/api/*.txt"
sec: true
status: ready
---

**Goal:** the data behind the queue's and the PR page's review status (UX §1.1, §1.4, §3.2, §6, P1, P5, P8, P10): freshness, verdict, runs and the last run on every PR, a review history per PR, a lazy repository tree at a pinned commit, and the GitHub base URL in `/api/meta`. The tree endpoint takes a path from the browser, so it is security-sensitive.

**Read:** `docs/UX.md` §1, §3 and §6-8, DESIGN §7.8, §11, §13, §14, IMPLEMENTATION §2-5 and §8, the `app`, `git` and `reviewfile` READMEs, `PrsController` (its `ReviewRuns` lookup through an `ObjectProvider`), `PrHeads`, `CodeController` (the pinned-commit and path checks), `SkepticProperties.Git.githubUrl`, `core.review.RebaseVerdicts`, `contracts/openapi.yaml` (`PrSummary.review`, `ReviewStatus`, `ReviewRun`, `/api/prs/{n}/reviews`, `/api/code/{sha}/tree`, `TreeListing`, `Meta.githubUrl`), `CLAUDE.md`.

**Consumes (do not edit):** `contracts/openapi.yaml` (frozen in the UX contract commit), `workflows` (`PrSnapshots`, `ReviewRuns`), `findings`, `reviewfile` (the typed view: metadata verdict and the Review log), `jobs`, `RebaseVerdicts` (UX-1 implements it; take it through an `ObjectProvider` so this package works before UX-1 merges, freshness `unknown` without it).

**Coordinator grants:** additive `GitObjects.tree(CommitSha, RepoPath dir)` returning `List<TreeEntry>` (name, path, kind) with a default that throws, the `TreeEntry` record, `InMemoryGit` and `GitContract` cases. No other `core` change.

**Shared file:** move only `GET /api/prs/{n}/reviews` and `GET /api/code/{sha}/tree` from `pending-operations.txt` to `implemented-operations.txt`.

**Deliver (each with a failing test first):**
- **`ReviewStatus`** on every `PrSummary` and `PrDetail`: `freshness` per UX §3.2 (reviewed head against the latest synced head and the stored rebase verdict for that pair), `running` (a REVIEW or CARRY_FORWARD job queued or running), `reviewedHead`, `verdict` from the review file metadata (`Approve` to `APPROVE`, `Request changes` or `Changes requested` to `REQUEST_CHANGES`, `Comment` to `COMMENT`, anything else `OTHER` with its text), `runs`, `lastRun`, `rebase`, `next`. The list endpoint stays one query per table, not one per PR (a test with 50 PRs counts the reads).
- **`GET /api/prs/{n}/reviews`:** the PR's review history, newest first, merging Skeptic's REVIEW, EXPORT and CARRY_FORWARD jobs (model, effort, cost, turns, context, status) with the review file's Review log entries (date, kind, head, verdict) so manual runs outside Skeptic appear too, as `source: FILE_LOG`. A job and the log entry it wrote are one row.
- **`GET /api/code/{sha}/tree?path=`:** one directory level at a pinned commit (`git ls-tree` through `ProcessRunner` in `git`), sorted folders first, at most 2,000 entries with `truncated`. The same pinned-commit refusal and `RepoPath` validation as `/file`: no `..`, no absolute path, no NUL, 400 otherwise. Symlinks listed as `LINK` and never followed. Submodules as `SUBMODULE`.
- **`Meta.githubUrl`** from `skeptic.git.github-url`.
- All text from the review file (verdict text, log entries) is untrusted and passed through as data.

**Acceptance:**
- Freshness table tests: each state of UX §3.2, including a running carry forward, a verdict recorded for an older head (ignored), and no `RebaseVerdicts` bean.
- Verdict mapping tests over the fixture review files, unknown text kept.
- History tests: jobs only, log only, both merged, ordering.
- Tree tests on the fixture repo: root, nested folder, a symlink, truncation, an unpinned SHA refused, `../`, `%2e%2e`, an absolute path and a NUL refused.
- `GitContract` tree cases pass on `InMemoryGit` and the real `git` module.
- OpenAPI contract tests for every changed or new response.

**Out of scope:** the since-the-last-review endpoint (UX-2), job fields (UX-4), any UI.

**Checks:** `CI=true ./gradlew :core:check :git:check :app:check`, `bin/check`, `bin/check-ownership UX-3`. A second review by a fresh agent with the diff and DESIGN §14 before merge.

**Report:** what was built, deviations, contract change requests, follow-ups.
