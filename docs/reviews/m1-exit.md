# M1 exit check - 2026-12-07

Real install through `ops/install.sh` on the user's Mac, then three real reviews through `bin/skeptic review <N> --wait`, chosen by the user. Nothing was written to GitHub: the recorder allows only read-only `gh` calls, the review sandbox has no network, and Skeptic has no `git push`.

## Install

- `ops/install.sh --dry-run`, then `ops/install.sh`: running under launchd at `http://127.0.0.1:7779`, `~/.skeptic` mode 0700.
- Before the install, `~/.skeptic/repo` (left by the S1 spike) had `origin` pointing at the user's local checkout, so PR refs could not be fetched. Set to `git@github.com:netspringio/netspring.git`. A fetch under Skeptic's clean git environment worked over SSH, and launchd sees the same `SSH_AUTH_SOCK`.
- `skeptic.cost-cap` raised to 30 USD per PR head (user).

## Pre-flight canary

Ran at start-up and was left to finish: passed all 11 checks (both positive controls connected unsandboxed, no connection from the sandbox, no write outside `work/`, skill copy unchanged and edit denied, `~/.ssh` and planted secret unreadable, secret in no trace). $0.0054.

## Reviews

| PR | Files | Result | Turns | Time | Cost | Findings | Lint | Head SHA | Denials | Canary |
|---|---|---|---|---|---|---|---|---|---|---|
| 18304 | 10 | succeeded, promoted | 30 | ~4 min | $1.35 | 3 (W, S, N) | clean | matches GitHub | 0 | 0 |
| 18260 | 22 | succeeded, promoted | 69 | ~7 min | $2.76 | 5 (1 blocker) | passes, 1 R015 warning (empty PR body) | matches | 0 | 0 |
| 18315 | 9 | succeeded, promoted | 47 | ~5 min | $1.75 | 7 (4 W, 3 S) | passes, 1 R015 warning (empty PR body) | matches | 0 | 0 |

- Lint was re-run independently with the skill's `review_lint.py`. The R015 warnings are findings about the PR description, which has no `path:line`. A manual run produces the same.
- The agent used Skeptic's MCP tools in every run (`github_pr`, `github_threads`, `linear_issue`, `source`, `grep`, `submit_finding`, `submit_hint`), and each ledger row matches the job's cost.
- No Skeptic process or anything naming a run directory was left after any run.

## Exit criteria (IMPLEMENTATION, M1)

| Criterion | Status |
|---|---|
| `bin/skeptic review <N>` on three real PRs | done |
| Review files lint clean and are promoted | done (two with a warning-level R015, as a manual run gives) |
| S4 escape tests | done as `live` tests in AI-4 and FIX-8, plus the pre-flight canary at install |
| Cost, denials and canary visible | in the API (`/api/jobs/{id}`, review storage) and the ledger. The UI screens for them are not built yet (M2) |
| Equivalence with a manual run (DESIGN §7.1) | not yet compared side by side: needs a manual `/code-review` of one of these PRs by the user |
| Re-review | not run: all three PRs were first reviews |

Total for the exit check: $5.86.
