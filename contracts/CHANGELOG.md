# Contracts changelog

One row per change to a file in `contracts/`, newest first. Changes before this file are in `README.md` under Changelog.

| Date | WP | File | Change | Breaks |
|---|---|---|---|---|
| 2026-12-11 | ANA-2 | `openapi.yaml`, `mcp-tools.json`, `core.plan` | `Plan.stories` (`Story`, `StoryNode`) and `Plan.verdicts` (`VerifierVerdict`) in `openapi.yaml` and the `plan` MCP output: each story's call tree flat in preorder, edge provenance (`RESOLVED`, `BY_NAME`, `OVERLAY`) and `source` (`INDEX`, `OVERLAY`, `BOTH`). `ReviewUnit.bundle` typed as `UnitBundle` (with `BundleCallSite`, `BundleEdge`), and the `unit` MCP output gains the same fields. `core.plan` gains `Story`, `StoryNode`, `StorySource`, `EdgeProvenance` and `VerifierVerdict`, and `Plan` gains `stories` and `verdicts` with its old constructor kept. Consumers: WF-5, APP-7, UI-8, UI-9, AI-9 | No, additive |
| 2026-12-11 | GRF-3 | `openapi.yaml` | Added `GET /api/code/{sha}/graph` (`GraphExport`, format `skeptic-graph` version 1) and `GET /api/code/{sha}/ids` (`IdMap`, format `skeptic-ids` version 1), the `ExportScope` parameter, the `IndexNotReady` response and the `INDEX_NOT_READY` problem code, and the `ExportSymbolId` schema | No, additive |
| 2026-12-11 | OVL-3 | `mcp-tools.json` | `overlay_finding.kind` takes the overlay's eight kinds (`bug`, `security`, `reliability`, `perf`, `drift`, `dead-code`, `debt`, `other`), as `findings import` in `repo-overlays` accepts them (`docs/design/overlay-format.md` §1.7, P5, decision 6). `reliability`, `perf`, `drift`, `dead-code`, `debt` and `other` are new | `performance`, `maintainability` and `docs` are refused now. The import rejected them anyway, so no finding that reached the overlay is lost. Nothing in Skeptic sends them |
