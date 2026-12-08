---
id: IDX-1
milestone: M3
depends: [S1, FND-3]
module: index
owns:
  - "modules/index/**"
  - "fixtures/minispring/**"
  - "fixtures/index/**"
sec: false
status: ready
---

**Goal:** the Java index (DESIGN §9.2-9.3): bind a commit of the main clone with JDT as S1 proved, and store symbols, references and overrides in `index.db` behind `core.code.CodeFacts`.

**Read:** DESIGN §9.1-9.5, IMPLEMENTATION §2-5 and §8, `spikes/s1/REPORT.md` (in full: classpath from `maven_install.json` and the Bazel cache by sha256, Immutables generation per commit and its input set, the bind settings, the 20 s and 2 GB budget), the S1 spike code under `spikes/s1/`, `modules/index/README.md`, `core.code` (`CodeFacts`, `SymbolFact`, `ReferenceFact`, `IndexStatus`, `CodeFactsContract`, `InMemoryCodeFacts`), `fixtures/minispring/README.md` and `expected.json`, `CLAUDE.md`.

**Consumes (do not edit):** `core.code`, `core.git` (`GitObjects` for checkouts), `core.process` (`ProcessRunner` for `javac`), `store`. The JDT dependency is in the version catalogue already (check `gradle/libs.versions.toml`; ask the coordinator for any change).

**Deliver:**
- Classpath builder from `maven_install.json` and the Bazel repository cache (sha256 lookup, linked with a `.jar` name), reporting artefacts not found.
- Immutables generation per commit (`javac -proc:only`) with S1's input set, through `ProcessRunner`.
- One-batch JDT bind at JLS 21 with bindings, bindings recovery and statements recovery, extracting in `acceptAST` and dropping each CU.
- Symbol IDs per DESIGN §9.3, stable across commits. References with kind and position, overrides, compile errors.
- `index.db` per commit (SQLite, module schema), commit lifecycle (building, ready, failed) and pruning of old commits.
- `CodeFacts` implementation over `index.db`, passing `CodeFactsContract`.
- A visitor extension point that IDX-2 will use for entry points.

**Acceptance:**
- `CodeFactsContract` passes on `fixtures/minispring` and the index matches `expected.json`.
- A `netspring`-tagged smoke on the main clone (`~/.skeptic/repo`, read-only: never fetch, check out or write there. Make a temporary worktree or export of a commit under the run directory instead): within S1's budget and resolution rate, numbers printed. Report the time, peak heap and resolution rate.
- No test needs the network. The JVM running the index stays under 4 GB.

**Checks:** `CI=true ./gradlew :index:check`, `CI=true ./gradlew :index:netspringTest`, `bin/check`, `bin/check-ownership IDX-1`.
