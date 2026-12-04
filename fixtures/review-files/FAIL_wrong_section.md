# PR #101 Review - Test file with finding in wrong section

| Review metadata | |
|---|---|
| PR | [#101](https://github.com/example/repo/pull/101) |
| Repo | example/repo |
| Author | test-author |
| Reviewed at head | `a3b7947349455c6cd34bd27f3fad4ef4b26b6598` |
| Head committed | 2026-01-09 10:00:00 +00:00 |
| Base branch | `master` |
| Base SHA | `7f056d95475d6f624639dcbe5b8b6a3053cf1450` |
| Stack position | 1 of 1 (not stacked) |
| Review performed | 2026-01-10 |
| Skill version | 2026-09-09 |
| GitHub review state | APPROVED |
| CI | Passing |
| Verdict | Approve |

## Summary

This file has a Warning-level finding placed in the Blockers section.

## Findings

#### Blockers (must fix)

##### 101-W1 - Warning in blocker section
- **Where:** `src/main/java/io/example/core/Calculator.java:9`
- **Raised:** 2026-01-10 · **Status:** Open
- **What:** This is a W finding but placed in Blockers section.
- **Failure:** A synthetic failure line so only the rule under test fires.
- **Rule:** Test rule

## Not verified

Nothing material was excluded.

## Review log

### 2026-01-10 - initial review @ `a3b7947349` (skill 2026-09-09) - Approve

| ID | Disposition | Rationale |
|---|---|---|
| 101-W1 | Open | Raised: wrong section |

## Verdict

**Approve.**
