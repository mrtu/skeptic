---
id: THR-2
milestone: THR
depends: [THR-1]
module: findings
owns:
  - "modules/findings/**"
  - "fixtures/findings/**"
sec: true
status: ready
---

**Goal:** threads and proposals in the findings store (`docs/design/finding-threads.md` §1, §3, §5.1): messages per finding, the agent's proposals as pending edits in a `PROPOSED` state the user accepts or rejects, the `ANCHOR` and `REOPEN` edit kinds through the export, proposals kept honest across merges, and the rollback planner. Text from the agent and from PR content is stored here and later rendered, so it is security-sensitive.

**Read:** `docs/design/finding-threads.md` (§1, §3, §4.2, §5, §6), THR-1's report and `findings.events`, `modules/findings/README.md` (pending edits, export, merge, drafts), DESIGN §7.7-7.8, §11.4, §14, IMPLEMENTATION §2-5 and §8, `reviewfile` (`ReviewFileEditor.insertFinding`, `removeFinding`, `appendLogEntry`), `LinterProbe` and `HumanPassProbe`, `CLAUDE.md`.

**Consumes (do not edit):** `core` (`AskSink`, `AskScope`, `ProposalKind`, `InMemoryAskSink` and `AskSinkContract` from the contract commit), `reviewfile`, `store`, `workflows.text.UntrustedText` rules (repeat them locally if the dependency is not allowed, and say so).

**Deliver:**

- **Migration V13:** `thread_message` (§1's fields) with THR-1's triggers, and `pending_edit` columns `origin`, `proposed_by_job`, `message`, `rationale`, `basis_json`, `decided_by`, `decided_at`, `reject_reason`. Existing rows are `USER`.
- **`findings.thread`:** `Threads` (`post(key, author, text, context, job, head, replyTo)`, `of(key)`, `size(key)`), the bounds of §1 (200 messages, 4,000 and 16,000 code points, system 500), control characters removed with line breaks kept, a full thread read-only. Events `MESSAGE_POSTED`.
- **Proposals in `findings.edits`:** `EditState.PROPOSED` and `REJECTED`, `EditOrigin` (`USER`, `AGENT_PROPOSAL`, `ROLLBACK`), `EditKind.ANCHOR` and `REOPEN`, `TEXT` payloads that may carry `RELATED` anchors (evidence). `PendingEdits.propose(key, payload, rationale, job, message)` runs every rule a user edit meets and answers `Refused` with a fix-it message, at most five per job and one per kind. `accept(edit, by, confirmStale)` (stale without confirmation is `CONFLICT` with code `PROPOSAL_STALE`), `reject(edit, by, reason)`. `pending(...)` returns `PENDING` only, `proposals(...)` `PROPOSED` only. Events `PROPOSAL_MADE`, `PROPOSAL_ACCEPTED`, `PROPOSAL_REJECTED`, `PROPOSAL_LAPSED`.
- **`AskSink` implementation** over `Threads` and `PendingEdits`, passing `AskSinkContract`: `reply` once per job (a second replaces the first until `seal(job)`), `propose` as above, `seal(job)` at the job's end attaches the job's proposals to its reply.
- **Staleness and lapses in the merge:** `basis` is status, severity, block hash and the ids of the finding's pending edits. A merge that changes a finding marks its proposals stale (computed, not stored), one that closes it lapses them (`REPLACED`, `closed_reason`), a `REOPEN` proposal excepted. An export lapses a proposal whose finding the file closed, as for edits.
- **Export of the new kinds:** `ANCHOR` writes `Where` and stores the stated anchor as E-2 does. `REOPEN` inserts the stored block again with an `Open` row "Reopened by the reviewer: <reason>" when a `ReopenProbe` (same shape as `HumanPassProbe`, keyed by the skill's scripts) says the linter accepts a closed id coming back, and otherwise refuses with `REOPEN_NEEDS_NEW_ID`, which the API turns into an offer to re-add with a new id ("Reopens <id>" in `What`).
- **Rollback planner** (`findings.rollback`): `plan(key, toEvent)` compares the event's `after` with the current effective state (store plus pending edits) and returns the inverse edits of §5.1, the approximations (a Fixed or Not relevant target voided) and a `planSha256`. `apply(key, toEvent, planSha256, by)` refuses `ROLLBACK_PLAN_CHANGED` when the plan moved, else creates the edits `ROLLBACK`, `PENDING`, with one `ROLLBACK_REQUESTED` event. A pending edit made since the target is undone rather than inverted.
- Drafts, `plan()` inputs and `ReviewDrafts`' digest of pending edits read `PENDING` only (a test pins each).
- README sections "Threads", "Proposals", "Rollback".

**Acceptance:**

- Proposal rules: every refusal a user edit has (line break, field marker, another PR's id, limits) is refused for a proposal with the same fix-it text, and the sixth proposal of a job and a second of one kind are refused.
- Accept turns a proposal into a pending edit by the user, replacing the user's pending edit of the same kind (`REPLACED`), and a text proposal merges with `Text.over`. Reject keeps the reason. Each writes its event.
- A merge that changes the finding makes its proposals stale, accept without confirmation is `PROPOSAL_STALE`, with it succeeds. A merge that closes the finding lapses them, a `REOPEN` survives.
- An export never writes a `PROPOSED` edit, and the review draft is unchanged by one.
- `ANCHOR` and `REOPEN` export with `DocumentedRulesLint`, `REOPEN` with a probe that refuses gives `REOPEN_NEEDS_NEW_ID`. A `skill`-tagged test runs the real linter in place for `REOPEN` and records what it decides.
- Rollback: plans for each row of §5.1's table on a fixture history, `ROLLBACK_PLAN_CHANGED` after a concurrent edit, and a rollback of a rollback restores the state between them.
- Hostile text (HTML, `<!-- -->`, a bidi override, a zero-width joiner, an `@org/team` mention) is stored as given apart from control characters, and a 4,001 code point message is refused.
- `AskSinkContract` passes on the real sink. `NoUnattributedEvents` stays installed.

**Out of scope:** the ask job (THR-4), MCP tools (THR-3), the API (THR-5).

**Checks:** `bin/build-slot env CI=true ./gradlew :findings:check`, `bin/build-slot ./gradlew :findings:skillTest` if the module has the task, `bin/build-slot bin/check`, `bin/check-ownership THR-2`.

**Report:** what was built, what the real linter says about a reopened id, deviations, contract change requests, follow-ups.
