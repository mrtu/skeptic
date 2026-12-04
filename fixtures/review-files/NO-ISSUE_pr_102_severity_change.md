# PR #102 Review - Add Division class

| Review metadata | |
|---|---|
| PR | [#102](https://github.com/example/repo/pull/102) |
| Repo | example/repo |
| Author | test-author |
| Reviewed at head | `e13fa1ce3a610aeb1f7c03715b80486d3bf8cb62` |
| Head committed | 2026-01-10 10:00:00 +00:00 |
| Base branch | `pr101-branch` |
| Base SHA | `b04ea6a28ba89f2fe0147a74bcb191cce921827b` |
| Stack position | 2 of 2 (stacked on PR #101) |
| Review performed | 2026-01-13 |
| Skill version | 2026-09-09 |
| GitHub review state | CHANGES_REQUESTED |
| CI | Passing |
| Verdict | Request Changes |

## Summary

This PR adds a Division class with divide functionality. After deeper analysis, the division by zero error handling was found to be insufficient for production use, warranting an upgrade from Warning to Blocker severity.

## Findings

#### Warnings (should fix)

##### 102-W1 - Division by zero throws unchecked exception
- **Where:** `src/main/java/io/example/core/Division.java:5-9`
- **Raised:** 2026-01-13 · **Status:** Open
- **What:** The divide method throws IllegalArgumentException for division by zero. This is an unchecked exception that callers may not handle, potentially crashing the application. Should return Optional or a Result type instead.
- **Failure:** A service endpoint calling `divide(10, 0)` without a catch block would return HTTP 500 and crash the request thread, as confirmed by production logs showing similar IllegalArgumentException crashes.
- **Rule:** Backend Correctness - Use checked exceptions or result types for expected failures
- **Note:** Severity promoted from Warning to Blocker on 2026-01-14 after production impact assessment

## Review log

### 2026-01-14 - severity change (skill 2026-09-09) - Request Changes

Promoted 102-W1 from Warning to Blocker after reviewing production error logs showing similar unchecked exceptions causing service failures.

| ID | Disposition | Rationale |
|---|---|---|
| 102-W1 | Open | Severity promoted to Blocker: production impact assessment shows this pattern causes service failures |

### 2026-01-13 - initial review @ `0f9d516e` (skill 2026-09-09) - Request Changes

Initial review of Division class. Raised 102-W1 as a warning.

| ID | Disposition | Rationale |
|---|---|---|
| 102-W1 | Open | Raised: `Division.java:5-9` throws unchecked exception |

## Not verified

- Tests not run locally.
- Impact on existing code that might call this method not assessed.

## Verdict

**Request Changes.** The division by zero handling (102-W1) is now a blocker after production impact assessment. This must be fixed before merge by using either Optional<Double> or a Result type to make the failure case explicit.
