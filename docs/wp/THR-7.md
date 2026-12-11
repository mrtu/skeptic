---
id: THR-7
milestone: THR
depends: [THR-6]
module: frontend
owns:
  - "frontend/src/features/history/**"
  - "frontend/src/features/thread/FindingDetail.tsx"
  - "frontend/src/features/workspace/search.ts"
  - "frontend/src/features/workspace/components/Panes.tsx"
  - "frontend/src/mocks/activity.ts"
  - "frontend/e2e/history*.spec.ts"
sec: false
status: ready
---

**Goal:** see how a finding and a review evolved, and roll a finding back (`docs/design/finding-threads.md` §4.3, §5.1, §9): the finding timeline in `FindingDetail`, a PR-level Activity tab in the right pane, and "Revert to here" with a preview of the inverse edits.

**Read:** `docs/design/finding-threads.md` (§4, §5, §6, §9), THR-6's report, `docs/UX.md` §1, `frontend/README.md`, `contracts/openapi.yaml` (`FindingEvent`, `Actor`, `FindingSnapshot`, `RollbackPlan`, the activity operation), `features/jobs/ReviewHistory.tsx`, `features/workspace/search.ts` (`RIGHT_TABS`), `CLAUDE.md`.

**Consumes (do not edit):** `src/ui`, `features/thread` other than `FindingDetail.tsx`, `features/edits`, `features/review/markdown`, the contract and generated types.

**Deliver:**

- **Timeline** (`features/history/Timeline`), in `FindingDetail`'s Timeline tab: events newest first, grouped by job, each with the actor's mark (Skeptic mark for agent jobs, person, gear for system, a warning for `UNATTRIBUTED`), operation in words, the change as a field diff from `before` and `after`, reason, head as `Sha`, time. `BACKFILLED` events say "from records before history was kept". Links to the job, the message, the edit. Paged with "Load older".
- **Activity tab** (`activity` added to `RIGHT_TABS`, key `6`): every finding's events and the PR's review runs on one time line, filters by actor kind and operation, each row linking to its finding (opens `FindingDetail`) or job.
- **Revert to here** on events that changed state: a dialog with the preview (`RollbackPlan`): each inverse edit as a field diff, the approximations in words (a Fixed target becomes a void), what is not reverted (§5.1), then Confirm with the plan's hash. `ROLLBACK_PLAN_CHANGED` shows the new plan. After it, the pending bar lists the rollback edits with their origin.
- Mocks in `mocks/activity.ts`: a history with every operation and actor, a rollback plan with an approximation, the plan-changed refusal.

**Acceptance:**

- Vitest: each operation renders its diff, grouping by job, paging, filters, a reverted event shows its `ROLLBACK_REQUESTED` link, the dialog's preview, confirm, plan changed, `6` opens Activity.
- Event reasons and snapshots are untrusted: rendered as text nodes, hostile strings inert.
- Playwright on the production build in both themes: open a finding's timeline, revert to an earlier event, see the rollback edits pending, open Activity and jump to a finding. Zero CSP violations, no request to another origin.

**Out of scope:** whole-file restore (THR-8).

**Checks:** `bin/build-slot bin/check`, `bin/build-slot yarn --cwd frontend e2e`, `bin/check-ownership THR-7`.

**Report:** what was built, deviations, contract change requests, follow-ups, bundle size change.
