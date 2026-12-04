# PR #101 Review - Add subtract method and User model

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

This PR adds a subtract method to the Calculator class and introduces a new User model.

## Findings

#### Warnings (should fix)

##### 101-W1 - Missing overflow protection in Calculator.subtract
- **Where:** `src/main/java/io/example/core/Calculator.java:9`
- **Raised:** 2026-01-10 · **Status:** Open
- **What:** The subtract method does not validate for integer overflow.
- **Failure:** `subtract(Integer.MIN_VALUE, 1)` wraps to `Integer.MAX_VALUE` without detection, causing silent data corruption.
- **Rule:** Backend Correctness - Validate inputs

## Architecture Notes

This section is not part of the standard skill format but may appear in some reviews to document architectural decisions.

The Calculator class follows the single-responsibility principle by focusing only on arithmetic operations. Future enhancements might include moving validation to a separate layer.

## Review log

### 2026-01-10 - initial review @ `a3b7947349` (skill 2026-09-09) - Approve

First pass. Raised 101-W1.

| ID | Disposition | Rationale |
|---|---|---|
| 101-W1 | Open | Raised: `Calculator.java:9` has no overflow protection |

## Not verified

- Tests not run locally. CI reported as passing.

## Verdict

**Approve.** One warning that should be addressed. Code is otherwise ready.
