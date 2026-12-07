---
id: FIX-10
milestone: M1
depends: [FIX-5, FIX-6, FIX-9]
module: app
owns:
  - "modules/app/**"
  - "bin/skeptic"
  - "ops/**"
  - "contracts/openapi.yaml"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/rundir/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/rundir/**"
sec: true
status: ready
---

**Goal:** fix the wave 3 review findings in the app, CLI and install, and close the M1 follow-ups there, so the exit check can start.

**Read:** `docs/reviews/wave3-review-fable.md` (cross-cutting X1-X3, F2-2, F5-3, F5-5, F5-6, F6-2, F6-3, F6-5), the FIX-5 and FIX-6 rows and open questions in `docs/WORK.md`, `docs/wp/FIX-9.md` (runs in parallel), the `app` README, `ops/README.md`, DESIGN §5, §7, §13, §14, `CLAUDE.md`.

**Coordination:** FIX-9 adds the queue's INTERRUPTED resume, the cost cap parameter, the `JobContext` shutdown flag and a run-directory cleanup. Do everything else first, then rebase on FIX-9 when `git log origin/master` shows it and finish the wiring parts. If it hasn't merged when the rest is done, report and stop.

**Deliver (each with a test that fails before the fix):**

- **X1 (high):** pass the reviews directory into `SyncSettings` (the one `ReviewWiring` already resolves), accept `oldBase` and `oldHead` in SYNC params, and an app-level re-review test that replays `rebase_check.sh` with no misses.
- **X2:** one integration test that syncs a fixture PR with a backslash path, a path with a space, a failing CI check and a thread without a path, then calls every read tool over real git and validates against the output schemas (it will depend on FIX-7: if FIX-7 hasn't merged, write it and mark which cases wait for it).
- X3: contract text matches the filters (Host, Origin, token lifetime).
- **F5-3:** close the process owners before or in parallel with the queue, and set `ExitTimeOut` in the plist (about 45 s). F5-5: wire `skeptic.cost-cap` into the ledger (after FIX-9). F5-6: drop a job's MCP semaphore when its token is revoked.
- **F6-1 (API side):** `POST /api/jobs/{id}/resume` resumes an interrupted review, tested. **F6-2:** one pre-flight runner bean registered as a process owner with a short `maxDuration`. F6-3: at start-up run the canary only when no record exists for the key, and delete pre-flight run directories after the run. F6-5: drop the inert `preflight-api` property, plist line and CLI hint.
- F2-2: `bin/skeptic review|sync --base <branch>`, or read the PR's base branch in the `refs` stage (choose and justify).
- **Follow-ups:** narrow the findings beans in `FindingsWiring` (one `FindingQuery` bean), move `ReviewExtras` into `SkepticProperties.Review`, schedule FIX-9's run-directory cleanup daily.

**Checks:** `CI=true ./gradlew :app:check`, `bin/check`, `bin/check-ownership FIX-10`.
