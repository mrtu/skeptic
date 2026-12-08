# PR #202 Review - Cache the tenant settings lookup

| Review metadata | |
|---|---|
| PR | [#202](https://github.com/example/repo/pull/202) |
| Repo | example/repo |
| Author | test-author |
| Reviewed at head | `3333333333333333333333333333333333333333` |
| Head committed | 2026-02-03 08:00:00 +00:00 |
| Base branch | `master` |
| Base SHA | `4444444444444444444444444444444444444444` |
| Stack position | 1 of 1 (not stacked) |
| Review performed | 2026-02-04 |
| Skill version | 2026-09-09 |
| GitHub review state | REVIEW_REQUIRED |
| CI | 2 success |
| Verdict | Request Changes |

## Summary

A draft with findings but no Review log yet, as a first pass looks before its log entry is written.

## Findings

#### Warnings (should fix)

##### 202-W1 - Cache never expires
- **Where:** `src/main/java/io/example/settings/SettingsCache.java:22`
- **Raised:** 2026-02-04 · **Status:** Open
- **What:** Entries are cached with no expiry.
- **Failure:** A settings change is never seen until the process restarts.
- **Rule:** Architecture Patterns - caches need an invalidation path

## Not verified

- The cache size under production load was not measured.

## Verdict

**Request Changes.** 202-W1 serves stale settings forever.
