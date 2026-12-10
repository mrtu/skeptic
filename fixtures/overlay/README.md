# Overlay fixture

A synthetic overlay checkout describing `fixtures/minispring`, laid out as the real checkout is (DESIGN §1.5). Nothing here is copied from a real overlay. Paths are relative to minispring's root, so `polymon/rest/ExperimentController.java` is `fixtures/minispring/polymon/rest/ExperimentController.java`.

```
global-index.yaml                       modules with their scope paths
polymon/.ai/                            module polymon, scope polymon/
polymon/handlers/graphql/.ai/           module polymon-graphql, scope polymon/handlers/graphql/ (nested)
opal/.ai/                               module opal, scope opal/
  index.json meta.json deps.json findings.json surfaces.json
```

- Every `meta.json` carries `sourceHash` = `pr101.head` from `fixtures/git/expected-manifest.json`. `fixtures/generate-from-manifest.sh` rewrites it and `fixtures/verify.sh` checks it.
- `polymon/.ai/index.json` holds an overload entry without parameters (`Calculator#add`), an entry with parameters (`ExperimentController#getExperiment(long)`, one of three overloads), and an entry without a symbol that the reader skips.
- `polymon-graphql` holds a type entry, a method entry with a flag, and an entry without a file (`CommonFetchers#sync`).
- Findings: one open and one fixed in `polymon`, one confirmed in `polymon-graphql`.
- Surfaces: `route`, `gql-type` and `gql-field`, the last in both the `type`/`field` and the `name` forms.
- Unknown keys (`summary`, `owner`, `confidence`, `pass`, `generatedBy`) are there on purpose: the reader ignores them.

`OverlayQueryContract` (core test fixtures) states what a reader must answer over this fixture. Tests copy it to a temporary directory before changing anything.
