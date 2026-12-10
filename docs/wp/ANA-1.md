---
id: ANA-1
milestone: M4
depends: [ANA-0]
module: analyse
owns:
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/changes/**"
  - "modules/analyse/src/*/java/dev/joao/skeptic/analyse/internal/changes/**"
  - "modules/analyse/src/main/resources/analyse/changes/**"
  - "modules/analyse/src/test/resources/changes/**"
  - "modules/analyse/README.md"
sec: false
status: ready
---

**Goal:** the changes stage of `analyse` (DESIGN §6.3): map the PR's hunks to the symbols that enclose them at base and head, classify each change, and classify every changed file by layer. This is the input of signals (ANA-3), impact and the plan (ANA-2) and the Flow tab's node colours.

**Read:** DESIGN §6.3, §6.5, §6.6 (layer weight in the risk formula), §9.3 (symbol ids), §1.4 (netspring layout), IMPLEMENTATION §2-5 and §8, `modules/analyse/README.md`, ANA-0's `internal/facts/SizeFactProvider` (its top-directory "layer" is coarser than this one), `core.code` (`CodeFacts.symbolsIn`, `SymbolFact`, `IndexStatus`), `core.git` (`PrDiff`, `FileDiff`, hunks, `GitObjects`), `CLAUDE.md`.

**Consumes (do not edit):** `core.code`, `core.git`, `core.pr.ReviewScope`, ANA-0's `facts` packages.

**Fakes:** `InMemoryCodeFacts`, `InMemoryGit`.

**Deliver:**
- **Types first, as their own commit,** so the coordinator can merge it alone and ANA-3 can start: in `analyse.changes`, `ChangeKind` (`ADDED`, `REMOVED`, `BODY`, `SIGNATURE`, `VISIBILITY`, `ANNOTATIONS`, `MOVED`, `RENAMED`), `ChangedSymbol` (base id and head id as `Optional`, kinds as a set, path at each side, the hunks that touch it, layer), `ChangedFile` (path, status, layer, whether it holds Java symbols), `Layer` (name and weight), `ChangeSet` (files, symbols, whether symbols were available at each side and why not). Javadoc on each.
- **`ChangeAnalyser.analyse(scope, diff, facts, git)`:**
  - Each hunk's removed lines map to the innermost named symbols at base and its added lines to those at head. A lambda or anonymous class rolls up to the nearest named member, as the graph diff does. Lines outside any method map to the type or field.
  - Pairing: the same id at both sides is `BODY`, `VISIBILITY` (modifiers), `ANNOTATIONS` or `SIGNATURE` (return type or throws) by what differs, several at once allowed. A changed parameter list changes the id (DESIGN §9.3), so a removed and an added member of the same type and name touched by the same hunk pair up as `SIGNATURE`. The same type and parameters with a new name and an equal normalised body is `RENAMED`. The same id in another file, or an equal body under another type, is `MOVED`. What stays unpaired is `ADDED` or `REMOVED`.
  - When a side's index is not `READY`, the change set says so and lists the files with their layer only, never "no symbol changed".
- **Layers:** ordered path rules from a resource (`analyse/changes/layers.json`): GraphQL handlers, REST, DAO and SQL, migrations, services, model, config, build (`BUILD`, `*.bzl`, `maven_install.json`), frontend (`firewatch/`), tests, docs, generated. Each with a weight for the risk formula, test-only and docs-only marked. The rules also name the project `CLAUDE.md` files that apply to a path (root plus every directory prefix holding one at the merge-base).
- README: what a change set holds, the pairing rules, the layer rules and how to change them.

**Acceptance:**
- Scenario tests with fakes, one per kind, plus: a lambda inserted in a method is `BODY` of the method, a renamed file with an unchanged class is `MOVED`, an overload added beside an unchanged one is `ADDED` without touching the other, a parameter type change is one `SIGNATURE` change, not a removal and an addition.
- A head that is not indexed gives a change set that says so, with files and layers.
- Layer rules: a test per rule on netspring-shaped paths, and first match wins.
- Deterministic order of files and symbols.

**Out of scope:** impact, risk and units (ANA-2), signals (ANA-3), storage and the job (WF-5).

**Checks:** `CI=true ./gradlew :analyse:check`, `bin/check`, `bin/check-ownership ANA-1`.
