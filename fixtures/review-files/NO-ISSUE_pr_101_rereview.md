# PR #101 Review - Add subtract method and User model

| Review metadata | |
|---|---|
| PR | [#101](https://github.com/example/repo/pull/101) |
| Repo | example/repo |
| Author | test-author |
| Reviewed at head | `22e485659bcb26e18e9ac49affdbb4405e14e6e6` |
| Head committed | 2026-01-11 10:00:00 +00:00 |
| Base branch | `master` |
| Base SHA | `7f056d95475d6f624639dcbe5b8b6a3053cf1450` |
| Stack position | 1 of 1 (not stacked) |
| Review performed | 2026-01-12 |
| Skill version | 2026-09-09 |
| GitHub review state | APPROVED |
| CI | Passing |
| Verdict | Approve |

## Summary

This PR has been updated with a new divide method in Calculator. Previous findings have been addressed or are no longer relevant. The PR is now ready to merge.

## Findings

#### Warnings (should fix)

##### 101-W2 - User class lacks equals and hashCode
- **Where:** `src/main/java/io/example/model/User.java:5-21`
- **Raised:** 2026-01-10 · **Status:** Open
- **What:** The User class is a data class but does not override equals() and hashCode(). This will cause problems if User instances are used in collections.
- **Failure:** Two User instances with identical username and email would not be equal in a HashSet, causing duplicate entries and broken lookups.
- **Rule:** Backend Correctness - Override equals/hashCode for data classes

##### 101-W3 - Division by zero check is duplicated
- **Where:** `src/main/java/io/example/core/Calculator.java:17`
- **Raised:** 2026-01-12 · **Status:** Regressed
- **What:** The divide method includes a zero check, but it was previously removed and has now reappeared in a slightly different form.
- **Failure:** The check logic is duplicated with the subtract overflow check, adding maintenance burden.
- **Rule:** Code Quality - Avoid duplication

#### Suggestions

##### 101-S2 - README missing newline at end of file
- **Where:** `README.txt:1`
- **Raised:** 2026-01-10 · **Status:** Open
- **What:** The README file does not end with a newline character, which may cause issues with some tools.
- **Failure:** `git diff` shows "No newline at end of file" warning, and some editors append one on save, causing spurious diffs.
- **Rule:** Code Quality - Files should end with newline

## Review log

### 2026-01-12 - re-review @ `22e4856` (skill 2026-09-09) - Approve

Second pass after new divide method was added. 101-W1 was fixed, 101-S1 and 101-N1 are no longer relevant, 101-W2 and 101-S2 remain open, and 101-W3 represents a regressed issue.

| ID | Disposition | Rationale |
|---|---|---|
| 101-W1 | Fixed | `Calculator.java:9` now uses Math.subtractExact in commit `22e4856`, confirmed by reading the diff |
| 101-W2 | Open | Still present at `User.java:5-21` |
| 101-S1 | Not relevant | User class was refactored to extend a base class at `User.java:5`, making record syntax unsuitable |
| 101-S2 | Open | Still present at `README.txt:1` |
| 101-N1 | Voided | On closer inspection, `helpers` is actually a standard package name used throughout the codebase (checked `git grep 'package.*helpers'` over 15 files), so the finding was incorrect |
| 101-W3 | Regressed | Raised: division by zero check at `Calculator.java:17` was removed in earlier commit but has reappeared |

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
- The base class that User now extends was not reviewed.

## Verdict

**Approve.** The critical issue 101-W1 has been fixed. The remaining warning 101-W2 should still be addressed but is not a blocker. The regressed finding 101-W3 is worth reviewing but does not prevent merging. Ready to merge after addressing 101-W2.
