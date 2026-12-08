# PR #301 Review - Cache the tenant settings

| Review metadata | |
|---|---|
| PR | [#301](https://github.com/example/repo/pull/301) |
| Repo | example/repo |
| Author | test-author |
| Reviewed at head | `3333333333333333333333333333333333333333` |
| Head committed | 2026-03-02 09:30:00 +00:00 |
| Base branch | `master` |
| Base SHA | `4444444444444444444444444444444444444444` |
| Stack position | 1 of 1 (not stacked) |
| Review performed | 2026-03-03 |
| Skill version | 2026-09-09 |
| GitHub review state | REVIEW_REQUIRED |
| CI | 3 success |
| Verdict | Request Changes |

## Summary

The PR caches tenant settings in memory. The cache is never invalidated, which is the main problem.

## Findings

#### Warnings (should fix)

##### 301-W1 - Cache is never invalidated
- **Where:** `src/main/java/io/example/settings/SettingsCache.java:20-28`
- **Raised:** 2026-03-01 · **Status:** Open
- **What:** Entries stay until the process restarts.
- **Failure:** A tenant that changes a setting keeps the old value until the next deploy.
- **Rule:** Correctness - caches need an invalidation path

##### 301-W2 - Cache is unbounded
- **Where:** `src/main/java/io/example/settings/SettingsCache.java:12`
- **Raised:** 2026-03-01 · **Status:** Open
- **What:** The map grows with every tenant.
- **Failure:** A deployment with many tenants runs out of heap.
- **Rule:** Concurrency & Performance - bounded caches

#### Suggestions

##### 301-S1 - Settings key is a string
- **Where:** `src/main/java/io/example/settings/SettingsCache.java:30`
- **Raised:** 2026-03-01 · **Status:** Open
- **What:** The key concatenates tenant and name.
- **Failure:** A tenant named `a:b` collides with tenant `a` and setting `b:...`.
- **Rule:** Correctness - structured keys

## Review log

### 2026-03-03 - re-review @ `3333333333` (skill 2026-09-09) - Request Changes

The new head adds a size check. 301-W3 is fixed by it.

| ID | Disposition | Rationale |
|---|---|---|
| 301-W1 | Open | Still no invalidation in `SettingsCache.java:20-28` |
| 301-W2 | Open | The size check only logs |
| 301-W3 | Fixed | `SettingsCache.java:40` now copies the map before iterating |
| 301-S1 | Open | Unchanged |

### 2026-03-01 - initial review @ `5555555555` (skill 2026-09-09) - Request Changes

First pass. Raised 301-W1, 301-W2, 301-W3 and 301-S1.

| ID | Disposition | Rationale |
|---|---|---|
| 301-W1 | Open | Raised: no invalidation |
| 301-W2 | Open | Raised: no bound |
| 301-W3 | Open | Raised: the iteration races with writes |
| 301-S1 | Open | Raised: string key |

## Not verified

- Behaviour under many tenants was not measured.

## Verdict

**Request Changes.** 301-W1 serves stale settings.
