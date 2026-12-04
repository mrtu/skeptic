# PR #103 Review - Special cases example

| Review metadata | |
|---|---|
| PR | [#103](https://github.com/example/repo/pull/103) |
| Repo | `example/repo` |
| Author | test-author |
| Reviewed at head | `def456789abcdef0123456789abcdef012345678` |
| Head committed | 2026-01-12 10:00:00 +00:00 |
| Base branch | `master` |
| Base SHA | `abc1234567890abcdef0123456789abcdef0123456` |
| Stack position | 1 of 1 (not stacked) |
| Review performed | 2026-01-12 |
| Skill version | 2026-09-09 |
| GitHub review state | APPROVED |
| CI | Passing |
| Verdict | Approve |

## Summary
Demonstrates Blocker severity and bare-basename Where format.

## Findings
#### Blockers (must fix)
##### 103-B1 - Critical authentication bypass
- **Where:** `src/main/java/io/example/AuthService.java:45`
- **Raised:** 2026-01-12 · **Status:** Open
- **What:** Authentication can be bypassed.
- **Failure:** System allows unauthenticated access.
- **Rule:** Security - Authentication required

#### Warnings (should fix)
##### 103-W1 - Bare basename example
- **Where:** `Calculator.java`
- **Raised:** 2026-01-12 · **Status:** Open
- **What:** Method lacks overflow protection.
- **Failure:** Integer overflow causes corruption.
- **Rule:** Correctness - Validate inputs

## Not verified
Nothing material was excluded.

## Review log
### 2026-01-12 - initial review @ `def4567` (skill 2026-09-09) - Hold

Raised blocker 103-B1, warning 103-W1.

| ID | Disposition | Rationale |
|---|---|---|
| 103-B1 | Open | Raised: `AuthService.java:45` authentication bypass |
| 103-W1 | Open | Raised: `Calculator.java` missing overflow |

## Verdict
**Hold for blocker fix.**
