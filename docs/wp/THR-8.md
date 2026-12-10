---
id: THR-8
milestone: THR
depends: [THR-5, THR-7]
module: workflows
owns:
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/restore/**"
  - "modules/workflows/src/*/java/dev/joao/skeptic/workflows/internal/restore/**"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/export/ExportBackups.java"
  - "modules/findings/src/*/java/dev/joao/skeptic/findings/export/Backups*.java"
  - "modules/app/src/*/java/dev/joao/skeptic/app/api/restore/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/RestoreWiring.java"
  - "modules/app/src/test/resources/api/*.txt"
  - "frontend/src/features/restore/**"
  - "frontend/src/features/workspace/components/PrHeader.tsx"
  - "frontend/src/mocks/restore.ts"
  - "frontend/e2e/restore*.spec.ts"
  - "fixtures/workflows/**"
sec: true
status: deferred
---

**Goal:** restore a PR's review file to an earlier version from the backups Skeptic already keeps (`docs/design/finding-threads.md` §5.2), as a new event, never by rewriting history. Only if the user answers yes to Q6. It replaces the review file, so it is security-sensitive.

**Read:** `docs/design/finding-threads.md` (§4, §5.2, §6), DESIGN §7.7-7.8, `modules/findings/README.md` (Backup, export), `modules/workflows/README.md` (Export, Carry forward, run directory expiry), `ExportBackups`, `Promoter`, `CarryForwardHandler`, `CLAUDE.md`.

**Coordinator grants:** `core.job.JobType.RESTORE_FILE` (deterministic, `writesReviewFile`), the `/api/prs/{n}/backups` and `/api/prs/{n}/restore` operations and `Backup`, `RestoreRequest` schemas in `contracts/openapi.yaml`, in one contract commit before this package.

**Consumes (do not edit):** `findings` (the merger's overload that takes an operation, `FILE_RESTORED`, `FindingEvents`, all from THR-1), `jobs`, the contract.

**Deliver:**

- **`findings.export.Backups`:** list a review file's backups (export, carry, and each review run's `previous.md` still on disk) with id, kind, job, time, SHA-256, `Reviewed at head`, read through `O_NOFOLLOW` like the runner's snapshot, never a link.
- **`workflows.restore.RestoreHandler`** for `RESTORE_FILE`, under the PR writer lock: refuse while a review runs or can resume (`REVIEW_RESUMABLE`), refuse a backup whose PR is not this PR, keep the current bytes as `<stem>.<job>.restore.md`, lint the chosen bytes as they are (`--no-previous`), promote with the byte check, merge the restored file as a review's merge does, in a scope attributed to the restore job, so each changed finding gets a `FILE_RESTORED` event (no `review-log-entry` event, as no log entry is written), and end `SUCCEEDED: RESTORED` or `NEEDS_ATTENTION: LINT_FAILED`, `CONFLICT`.
- **API:** `GET /api/prs/{n}/backups`, `POST /api/prs/{n}/restore {backup}` (session token, enqueues the job).
- **UI:** "Restore an earlier file" in the PR header's menu: the list, a diff against the current file, a confirmation that says newer log entries leave the file and how to undo it (restore the backup this restore makes).

**Acceptance:**

- Restore an export's backup on the fixture PR: the file has the old bytes, the replaced bytes are a backup, findings take the file's statuses, `FILE_RESTORED` events, and restoring the new backup brings the file back byte for byte.
- Refusals: a running review, a resumable review, another PR's backup, a backup that is a symbolic link, a file changed during the job (`CONFLICT`).
- Pending edits are untouched, and the next export lapses those whose finding the restore closed.
- OpenAPI validation, session token required, Playwright restore flow in both themes with zero CSP violations.

**Checks:** `bin/build-slot env CI=true ./gradlew :findings:check :workflows:check :app:check`, `bin/build-slot bin/check`, `bin/build-slot yarn --cwd frontend e2e`, `bin/check-ownership THR-8`.

**Report:** what was built, deviations, contract change requests, follow-ups. A security review follows before merge.
