---
id: ANA-0
milestone: M1
depends: [FND-2]
module: analyse
owns:
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/*.java"
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/facts/**"
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/internal/facts/**"
  - "modules/analyse/src/test/resources/facts/**"
  - "modules/analyse/README.md"
  - "modules/analyse/build.gradle.kts"
sec: false
status: ready
---

**Goal:** facts pack tier 1 (DESIGN §6.7): deterministic, measured facts about a PR, stored as `facts.json` and rendered into a capped summary for the addendum.

**Read:** DESIGN §6.5, §6.7, §7.5, §8.1, IMPLEMENTATION §2-5 and §8, `modules/analyse/README.md`, `CLAUDE.md`.

**Consumes (do not edit):** `core.facts` (`Fact`, `FactKind`, `FactSource`, `FactsPack`, `FactContext`, `FactProvider`, `FactsStore`), `core.pr` (`PrSnapshot`, `PrContext`, `CiCheck`, `ReviewThread`), `core.git` (`PrDiff`, `FileDiff`, `GitObjects`), `FindingQuery` (prior findings and pending decisions), `fixtures/git`, `fixtures/gh/pr101`.

**Fakes:** `InMemoryGit`, `InMemoryPrSnapshots`, `InMemoryFindings`, `InMemoryFactsStore`.

**Deliver:**

- `FactsBuilder` that runs every registered `FactProvider` over a `FactContext` and assembles a `FactsPack` with stable IDs (`F1`, `F2`, ...) in a deterministic order. Providers are the extension point FIN-2, IDX-1 and ANA-2 use for tiers 2-4.
- Tier 1 providers, one class each: size by layer, file classes (generated, test, docs, config), CI checks with failing job names and recorded log excerpts, unresolved threads, stack position, dependency and build changes (`maven_install.json`, `BUILD`), Flyway migrations added or edited, config keys, GraphQL schema files, text-level signals without an index (broad catch, empty catch, `@Disabled`, `TODO` without a ticket, on added lines only), prior review findings, dispositions and pending decisions.
- `facts.json` serialisation (Jackson), and a summary renderer with a token cap (default about 2,000 tokens, estimated conservatively) that drops lower-priority facts first and says how many it dropped.
- Untrusted text (file names, log excerpts, thread bodies) quoted and escaped in the summary, never interpolated as prose.

**Acceptance:**

- Golden `facts.json` and summary for the `fixtures/git` repo with `fixtures/gh/pr101` (goldens under `modules/analyse/src/test/resources/facts/`).
- One positive and one negative test per text-level signal.
- Hostile file names and CI logs (Markdown fences, "ignore previous instructions", newlines in names) stay quoted in the summary.
- The summary stays under the cap for a synthetic PR with 500 files and long logs.

**Out of scope:** tiers 2-4, MCP tools that serve facts (MCP-1), storage wiring in sync (WF-1).

**Checks:** `CI=true ./gradlew :analyse:check`, `bin/check`, `bin/check-ownership ANA-0`.

**Report:** what was built, deviations from the design, contract change requests, follow-ups.
