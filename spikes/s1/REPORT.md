# S1 - JDT batch bind of netspring

**Result: pass.** One standalone `ASTParser.createASTs` batch binds all of netspring at the `master` checkout used, once the Immutables sources are generated first.

## Measured (netspring `master`, 1,861 files plus 143 generated, JDK 21, `-Xmx4g`)

| Step | Time | Notes |
|---|---|---|
| Classpath from `maven_install.json` | <1 s | 424 of 426 artefacts (2 are pom-only) |
| Immutables generation (`javac -proc:only`) | 4.4 s | 250 input files, 143 generated (bazel-bin has 142 distinct) |
| JDT bind and extraction | 13.0 s | Peak heap 2.04 GB (sum of heap pool peaks) |

| Metric | Without generation | With generation | Target |
|---|---|---|---|
| Compile errors | 20,647 | 853 | - |
| Call sites resolved | 83.8% | 99.83% (387,940 sites) | - |
| Netspring calls resolved, strict (unresolved counted unless provably non-netspring) | 74.0% | 99.78% | 90% |

The "lenient" figure the earlier version reported (100%) is circular, because an unresolved call rarely has a resolvable receiver. Use the strict figure.

## What IDX-1 must do

1. **Classpath.** Map `maven_install.json` artefacts to the Bazel repository cache by sha256. The cache files are named `file`, with no extension. JDT picks the archive format from the extension and reports "invalid environment settings" otherwise, so link each one as `<artefact>-<version>.jar`.
2. **Generate Immutables sources per commit.** netspring uses `@PolymonImmutableStyle` with `typeImmutable = "*T"` (`BloqT`, `AppT`, and so on). Without them about 20k errors cascade. Run `javac -proc:only --release 21 -processorpath <org.immutables:value jar> -cp <classpath> -s <gen>`.
   - **Input set matters.** Passing every file makes javac skip processing altogether: unresolved *member* references are unrecoverable errors. Passing only the annotated files makes the processor write unresolved attribute types without imports. Use the annotated files plus `package-info.java`, plus the files they import or reference in the same package, two hops (250 files).
   - Bazel output (`bazel-bin/**/_javac/**`) is not usable: it only matches the last built commit.
3. **Bind.** `setEnvironment(jars, null, null, true)`, compliance 21, `setResolveBindings`, `setBindingsRecovery`, `setStatementsRecovery`, then `createASTs(allFiles, null, new String[0], requestor, null)`. Extract in `acceptAST` and drop each CU.
4. **Budget.** About 20 s and 2 GB per commit.

## Remaining errors (853)

- `*DaoSqlCatalog` constants, from a second netspring generator (`tools/JdbiSqlCatalog.java`). About 250 errors. IDX-1 can run it the same way, or accept the gap.
- gRPC stubs (`IngressStub`) and a few test-only jars (`org.junit.Assert.assertThrows`).

## Not checked

- Callers spot-check against IntelliJ (`out/callers-sample.md` is generated for that).
- Older commits. The same steps should apply.

## S1b addendum (2026-12-04)

Three commits, six months apart, all with the Immutables jar pinned by coordinate (`org.immutables:value` 2.10.1) and SHA-256:

| Commit | Date | Bind | Peak heap | Strict resolution | Missing jars |
|---|---|---|---|---|---|
| ef82fad3a0 | 2026-12-03 | 13.1 s | 2.14 GB | 99.78% | 2 |
| 2dd19f43e6 | 2026-09-03 | 13.1 s | 2.02 GB | 99.66% | 3 |
| 6c5db1f887 | 2026-06-03 | 14.1 s | 1.87 GB | 99.64% | 2 |

- Generation success is judged by generated file count, because `javac` exits 1 on success here.
- The strict metric counts every unresolved call as netspring unless provably not.
- Caller precision: 30 of 30 sampled callers correct. The two the script flagged are `this.field_ = param` constructor sites, which are valid.
- Still not checked: the IntelliJ comparison. It moves to the M3 exit check.
- Scripts: `run-three-commits.sh`, `verify-callers.sh`.
