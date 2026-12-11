# Contracts changelog

One row per change to a file in `contracts/`, newest first. Changes before this file are in `README.md` under Changelog.

| Date | WP | File | Change | Breaks |
|---|---|---|---|---|
| 2026-12-11 | OVL-3 | `mcp-tools.json` | `overlay_finding.kind` takes the overlay's eight kinds (`bug`, `security`, `reliability`, `perf`, `drift`, `dead-code`, `debt`, `other`), as `findings import` in `repo-overlays` accepts them (`docs/design/overlay-format.md` §1.7, P5, decision 6). `reliability`, `perf`, `drift`, `dead-code`, `debt` and `other` are new | `performance`, `maintainability` and `docs` are refused now. The import rejected them anyway, so no finding that reached the overlay is lost. Nothing in Skeptic sends them |
