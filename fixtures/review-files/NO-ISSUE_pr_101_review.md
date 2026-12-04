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

This PR adds a subtract method to the Calculator class and introduces a new User model. The changes also include moving StringHelper to a new package, adding a binary logo, and including a README file. Overall the changes are well-structured and follow good coding practices.

## Findings

#### Warnings (should fix)

##### 101-W1 - Missing overflow protection in Calculator.subtract
- **Where:** `src/main/java/io/example/core/Calculator.java:9`
- **Raised:** 2026-01-10 · **Status:** Open
- **What:** The subtract method does not validate for integer overflow.
- **Failure:** `subtract(Integer.MIN_VALUE, 1)` wraps to `Integer.MAX_VALUE` without detection, causing silent data corruption.
- **Rule:** Backend Correctness - Validate inputs

##### 101-W2 - User class lacks equals and hashCode
- **Where:** `src/main/java/io/example/model/User.java:5-21`
- **Raised:** 2026-01-10 · **Status:** Open
- **What:** The User class is a data class but does not override equals() and hashCode(). This will cause problems if User instances are used in collections.
- **Failure:** Two User instances with identical username and email would not be equal in a HashSet, causing duplicate entries and broken lookups.
- **Rule:** Backend Correctness - Override equals/hashCode for data classes

#### Suggestions

##### 101-S1 - Consider using record for User class
- **Where:** `src/main/java/io/example/model/User.java:5`
- **Raised:** 2026-01-10 · **Status:** Open
- **What:** Since User is a simple immutable data class, it could be implemented as a Java record to reduce boilerplate.
- **Failure:** The current implementation requires 15 lines of manual getters and constructor that a record would generate in one line.
- **Rule:** Code Quality - Use modern Java features

##### 101-S2 - README missing newline at end of file
- **Where:** `README.txt:1`
- **Raised:** 2026-01-10 · **Status:** Open
- **What:** The README file does not end with a newline character, which may cause issues with some tools.
- **Failure:** `git diff` shows "No newline at end of file" warning, and some editors append one on save, causing spurious diffs.
- **Rule:** Code Quality - Files should end with newline

#### Nitpicks

##### 101-N1 - Package name could be more specific
- **Where:** `src/main/java/io/example/helpers/StringHelper.java:1`
- **Raised:** 2026-01-10 · **Status:** Open
- **What:** The package name `helpers` is very generic. Consider `text` or `string` for better clarity.
- **Rule:** Code Style - Meaningful package names

## Review log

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
- Performance impact of the renamed StringHelper package not measured.
- Binary logo format not validated beyond file extension.

## Verdict

**Approve.** The changes are solid and well-implemented. The two warnings (101-W1 and 101-W2) should be addressed but are not blockers for this PR. The suggestions and nitpick are optional improvements. The code is ready to merge once the warnings are fixed.
