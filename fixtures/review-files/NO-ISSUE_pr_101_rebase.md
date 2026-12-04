# PR #101 Review - Add subtract method and User model

| Review metadata | |
|---|---|
| PR | [#101](https://github.com/example/repo/pull/101) |
| Repo | example/repo |
| Author | test-author |
| Reviewed at head | `76129b61d73944b3fc7ebb0ecbe5ef0c997b9286` |
| Head committed | 2026-01-13 10:00:00 +00:00 |
| Base branch | `master` |
| Base SHA | `98d2389aee156c33433c0975ebfd57d8e5453add` |
| Stack position | 1 of 1 (not stacked) |
| Review performed | 2026-01-13 |
| Skill version | 2026-09-09 |
| GitHub review state | APPROVED |
| CI | Passing |
| Verdict | Approve |

## Summary

This is a rebase of PR #101 onto a newer master. No substantive changes from the previous review.

## Findings

#### Warnings (should fix)

##### 101-W2 - User class lacks equals and hashCode
- **Where:** `src/main/java/io/example/model/User.java:5-21`
- **Raised:** 2026-01-10 · **Status:** Open
- **What:** The User class is a data class but does not override equals() and hashCode(). This will cause problems if User instances are used in collections.
- **Failure:** Two User instances with identical username and email would not be equal in a HashSet, causing duplicate entries and broken lookups.
- **Rule:** Backend Correctness - Override equals/hashCode for data classes

## Review log

### 2026-01-13 - re-review @ `76129b6` (skill 2026-09-09) - Approve

Rebase-only change. The head commit changed from `22e4856` to `76129b6` due to rebase onto master `98d2389`. No files changed, findings carried forward.

| ID | Disposition | Rationale |
|---|---|---|
| 101-W1 | Fixed | Carried forward: still uses Math.subtractExact from previous review |
| 101-W2 | Open | Carried forward: still present at `User.java:5-21` |
| 101-S1 | Not relevant | Carried forward: User still extends base class |
| 101-S2 | Fixed | Carried forward: README still ends with newline from previous fix |
| 101-N1 | Voided | Carried forward: helpers package name confirmed standard |
| 101-W3 | Fixed | Carried forward: duplication was removed in previous review |

### 2026-01-12 - re-review @ `22e4856` (skill 2026-09-09) - Approve

Second pass after new divide method was added. 101-W1 was fixed, 101-S1 and 101-N1 are no longer relevant, 101-W2 and 101-S2 remain open, and 101-W3 represents a regressed issue.

| ID | Disposition | Rationale |
|---|---|---|
| 101-W1 | Fixed | `Calculator.java:9` now uses Math.subtractExact in commit `22e4856`, confirmed by reading the diff |
| 101-W2 | Open | Still present at `User.java:5-21` |
| 101-S1 | Not relevant | User class was refactored to extend a base class at `User.java:5`, making record syntax unsuitable |
| 101-S2 | Fixed | `README.txt` now ends with newline in commit `22e4856` |
| 101-N1 | Voided | On closer inspection, `helpers` is actually a standard package name used throughout the codebase, checked via grep |
| 101-W3 | Fixed | Division by zero check duplication removed in commit `22e4856` |

### 2026-01-10 - initial review @ `a3b7947349` (skill 2026-09-09) - Approve

First pass. Reviewed Calculator additions, User model, StringHelper refactoring, and file structure changes. Raised 101-W1, 101-W2, 101-S1, 101-S2, 101-N1.

| ID | Disposition | Rationale |
|---|---|---|
| 101-W1 | Open | Raised: `Calculator.java:9` has no overflow protection |
| 101-W2 | Open | Raised: `User.java:5-21` missing equals/hashCode |
| 101-S1 | Open | Raised: `User.java:5` could use record syntax |
| 101-S2 | Open | Raised: `README.txt:1` missing trailing newline |
| 101-N1 | Open | Raised: `StringHelper.java:1` generic package name |

## Not verified

- Tests not run locally. CI reported as passing.

## Verdict

**Approve.** This is a rebase-only change with no substantive differences. 101-W2 remains open but is not a blocker. Ready to merge once 101-W2 is addressed.
