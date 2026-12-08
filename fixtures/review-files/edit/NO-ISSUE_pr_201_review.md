# PR #201 Review - Add a rate limiter to the export endpoint

| Review metadata | |
|---|---|
| PR | [#201](https://github.com/example/repo/pull/201) |
| Repo | example/repo |
| Author | test-author |
| Reviewed at head | `1111111111111111111111111111111111111111` |
| Head committed | 2026-02-01 09:30:00 +00:00 |
| Base branch | `master` |
| Base SHA | `2222222222222222222222222222222222222222` |
| Stack position | 1 of 1 (not stacked) |
| Review performed | 2026-02-02 |
| Skill version | 2026-09-09 |
| GitHub review state | REVIEW_REQUIRED |
| CI | 3 success |
| Verdict | Request Changes |

## Summary

The PR adds a token-bucket limiter in front of the export endpoint. The bucket is shared across tenants, which is the main problem.

## Findings

#### Warnings (should fix)

##### 201-W1 - Bucket is shared across tenants
- **Where:** `src/main/java/io/example/export/ExportLimiter.java:40-52`
- **Raised:** 2026-02-02 · **Status:** Open
- **What:** One static bucket serves every tenant.
- **Failure:** A tenant exporting in a loop drains the bucket and every other tenant gets 429 until it refills.
- **Rule:** Concurrency & Performance - per-tenant limits

##### 201-W2 - Refill uses wall-clock time
- **Where:** `src/main/java/io/example/export/ExportLimiter.java:61`
- **Raised:** 2026-02-02 · **Status:** Open
- **What:** The refill reads `System.currentTimeMillis()`.
- **Failure:** An NTP step backwards stops the refill until the clock catches up, so exports fail for that long.
- **Rule:** Concurrency & Performance - monotonic clocks for intervals

#### Suggestions

##### 201-S1 - Limit is hard-coded
- **Where:** `src/main/java/io/example/export/ExportLimiter.java:18`
- **Raised:** 2026-02-02 · **Status:** Open
- **What:** The limit of 10 per minute is a constant.
- **Failure:** Raising the limit for one large customer needs a deploy.
- **Rule:** Configuration & Rollout - limits are configuration

#### Nitpicks

##### 201-N1 - Typo in log message
- **Where:** `src/main/java/io/example/export/ExportLimiter.java:70`
- **Raised:** 2026-02-02 · **Status:** Open
- **What:** "exeeded" should read "exceeded".
- **Rule:** Spelling & Locale

## Design notes

Free text the parser does not model, kept verbatim by every edit.

| Option | Cost |
|---|---|
| Per-tenant bucket | one map entry per tenant |

## Review log

### 2026-02-02 - initial review @ `1111111111` (skill 2026-09-09) - Request Changes

First pass. Raised 201-W1, 201-W2, 201-S1 and 201-N1.

| ID | Disposition | Rationale |
|---|---|---|
| 201-W1 | Open | Raised: `ExportLimiter.java:40-52` holds one static bucket |
| 201-W2 | Open | Raised: `ExportLimiter.java:61` refills from the wall clock |
| 201-S1 | Open | Raised: `ExportLimiter.java:18` hard-codes the limit |
| 201-N1 | Open | Raised: `ExportLimiter.java:70` misspells exceeded |

## Not verified

- Load behaviour under many tenants was not measured.

## Verdict

**Request Changes.** 201-W1 lets one tenant starve the others.
