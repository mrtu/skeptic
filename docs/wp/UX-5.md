---
id: UX-5
milestone: UX
depends: [FIX-22]
module: findings
owns:
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/draft/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/internal/draft/**"
  - "modules/findings/src/main/resources/db/findings/V10__*.sql"
  - "modules/findings/src/test/resources/draft/**"
  - "modules/findings/src/main/java/dev/joao/skeptic/findings/FindingsModule.java"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/drafts/**"
  - "fixtures/findings/draft/**"
  - "modules/app/src/test/resources/api/*.txt"
sec: true
status: ready
---

**Goal:** the store and API for the GitHub review the user prepares in Skeptic and posts by hand (UX §5, L2, N2): a draft per PR and head with a summary, an event and line comments, generated from the review file and then edited by the user. Nothing here talks to GitHub. It stores and serves user and agent text through a new endpoint that takes input, so it is security-sensitive.

**Read:** `docs/UX.md` §5 and §8, `docs/feedback/2026-12-10-first-look.md` (the L2 decision), DESIGN §2.3, §7.8, §11.4, §12, §13, §14, IMPLEMENTATION §2-5 and §8, the `findings` and `reviewfile` READMEs (the typed view: Summary, findings, Verdict), FIN-2's anchors and remap, `contracts/openapi.yaml` (`/api/prs/{n}/draft`, `ReviewDraft`, `DraftComment`), the session-token filter, `CLAUDE.md`.

**Consumes (do not edit):** `core`, `reviewfile`, `contracts/openapi.yaml` (frozen in the UX contract commit), `FindingQuery`, `AnchorService`.

**Coordinator grants:** `FindingsModule` gains only the accessor for the draft store. Migration `V10` in `db/findings`.

**Shared file:** move only the three draft operations from `pending-operations.txt` to `implemented-operations.txt`.

**Deliver (each with a failing test first):**
- **`draft.ReviewDrafts`:** get, save (whole draft, optimistic `version`, a conflict result on a stale one), regenerate. SQLite table `review_draft` (PR, head, version, event, body, body origin, comments JSON, generated from hash and time, updated at).
- **Generation** on the first get for a head with a promoted review: the body from the review file's Summary and Verdict sections (verbatim Markdown), the event from the verdict (`Approve` to `APPROVE`, changes to `REQUEST_CHANGES`, else `COMMENT`), one comment per `OPEN` or `REGRESSED` finding at its primary head anchor (`**<id> - <title>**`, then the finding's what and failure fields), origin `AGENT`. Findings with no head anchor go in the body under "Other findings". No promoted review: an empty draft, origin `HUMAN`.
- **Edits:** a saved body or comment whose text differs from the generated text becomes `EDITED` (or `HUMAN` when added by the user). `posted` is a flag the user sets.
- **Regenerate:** rebuilds `AGENT` parts from the current review file and keeps every `EDITED` and `HUMAN` part, returning which parts changed.
- **Outdated:** a draft for an older head is served with `outdated: true` and each comment's `anchorState` at the latest head (FIN-2 remap). It is never moved silently.
- **Limits:** body at most 65,536 characters, at most 200 comments of 65,536 each, path a valid `RepoPath` in the PR's changed files at that head, line ranges inside the file, 400 otherwise. Control characters other than tab and newline removed on save.
- **API** (`api/drafts`): `GET` and `PUT /api/prs/{n}/draft`, `POST /api/prs/{n}/draft/regenerate`, session token on the mutating calls, 409 on a stale version with the current draft in the problem.

**Acceptance:**
- Generation golden tests over `fixtures/review-files/` (a review, a re-review with fixed findings, a lint-failing file: read-only generation still works, a finding with no anchor).
- Edit and regenerate keep human text, a stale version conflicts, an outdated draft flags a moved and a lost comment.
- Limits and validation: oversize, unknown path, a line beyond the file, a path with `..`.
- Hostile text (HTML, `<!-- -->`, `javascript:` links, `@mentions`, bidi characters) is stored and served as given, apart from control characters: the client's pre-post check shows it, the server never rewrites Markdown.
- OpenAPI contract tests for each operation, a refusal without the session token.
- No class or test reaches `gh` or the network.

**Out of scope:** the editor and preview (UX-10), any GitHub write (N2).

**Checks:** `CI=true ./gradlew :findings:check :app:check`, `bin/check`, `bin/check-ownership UX-5`. A second review by a fresh agent with the diff and DESIGN §14 before merge.

**Report:** what was built, deviations, contract change requests, follow-ups.
