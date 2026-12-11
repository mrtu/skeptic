# Overlay fixture

A synthetic overlay checkout describing `fixtures/minispring`, in the real overlay's layout and shapes (`docs/design/overlay-format.md` §1). Nothing here is copied from a real overlay: names, prose, ids and hashes are invented. Paths are relative to minispring's root, so `polymon/rest/ExperimentController.java` is `fixtures/minispring/polymon/rest/ExperimentController.java`.

```
.ai/meta.json                                  module ".", the root: no scope, owns every path no other module does
polymon/.ai/                                   module "polymon", scope.path polymon
  meta.json index.json findings.json surfaces.json deps.json
  global-index.yaml                            hand-written, read only for its entryPoints questions
polymon/handlers/graphql/.ai/                  module "polymon/handlers/graphql", nested in polymon
  meta.json index.json findings.json surfaces.json deps.json
opal/.ai/                                      module "opal": no surfaces.json or deps.json, as real modules may lack them
  meta.json index.json findings.json
  global-index.yaml                            the second hand-written one
```

- A module is a directory holding `.ai/meta.json`, named by its path. Its scope is `meta.json` `scope.path`, and every path in its other files is relative to that scope, or to the repository with a leading `/`.
- Every `meta.json` carries `status.sourceHash` = `pr101.head` from `fixtures/git/expected-manifest.json`, with `status.lastReviewedAt` and `lastReviewedBy`. The root also has the top-level `sourceHash` the builder keeps as its snapshot base. Findings carry the same hash as their own `sourceHash`.
- Entries have `name` and `kind`, never a package or parameters. `Calculator.add` and `svc.ExperimentController.getExperiment` (with a namespace prefix) name overloaded methods, so the join marks them ambiguous. `gql.CommonFetchers.sync` has a prefix too. `graphqlSchema` (kind `module`) is listed but never joined. One entry has no name, which the reader skips and counts.
- Flags are `{note, at}`, with the evidence `file:line` inside the note, relative to the scope.
- Findings have `F-` hex ids, string evidence with `start-end` ranges, and one repository path with a leading `/` (polymon's finding on opal's migration). One is `fixed` and never shown.
- Surfaces are `entries` of `route` (`GET /api/x`, one verb in lower case) and `gql-field` (`Query.experiment`) and `gql-type`, files relative to the scope.
- Dependencies are `outbound` items with `targetAi`, or only a `target`. `inbound` and `internal` are ignored.
- Unknown keys (`$schema`, `visibility`, `tags`, `members`, `fileOverviews`, `detail`, `context`, `history`, `flows`, `changelog`, `layers`, `modules`) are there on purpose: the reader ignores them.

`OverlayReaderFixtureTest` (overlay module) states what a reader answers over this fixture, and `OverlayQueryContract` (core test fixtures) will once the coordinator moves it to the new names. Tests copy the fixture to a temporary directory before changing anything.
