# analyse

Changes, impact, signals, risk and plan.

- **Public API:** `dev.joao.skeptic.analyse`. Everything under `dev.joao.skeptic.analyse.internal` is private to this module.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :analyse:check`

## Changes (`analyse.changes`, DESIGN §6.3)

`ChangeAnalyser.analyse(scope, diff, facts, git)` gives the PR's `ChangeSet`. It reads the index as one snapshot and has no side effects. The sides are the diff's merge-base and head, and the scope's head must be the diff's head.

### What a change set holds

- `files`: every file of the diff, sorted by path, each a `ChangedFile` with:
  - its status and base path
  - its `Layer`
  - whether it holds Java symbols
  - the project `CLAUDE.md` files that apply to it: the root one and the one in every directory above it, as they exist at the merge-base, root first
  - the `/code-review` skill references its path names
- `symbols`: the named symbols the hunks touch, each a `ChangedSymbol` with:
  - its base and head ids and locations, either absent for an added or removed symbol
  - its kinds and the hunks that touch it
  - the layer of its file
  - sorted by file, then first line, then id
- `baseIndex` and `headIndex`: whether each side is indexed, and if not, why (`NOT_INDEXED`, `INDEXING`, `FAILED`). When either side is not `READY`, `symbols` is empty and `symbolsAvailable()` is false. The files and their layers are still listed. An empty symbol list without that flag never means "no symbol changed".

### Mapping hunks to symbols

- Each removed line maps to the innermost declaration around it at the merge-base, and each added line to the one at the head.
- A lambda or anonymous class rolls up to the nearest named member outside it, as the graph diff does. Lambdas and anonymous classes are never listed.
- A line outside every method belongs to the type or field around it. A line outside every declaration (package, imports) belongs to none.
- A renamed file's top-level types count as touched at both sides, and a copied file's at the head, so a move with no changed line still shows.

### Pairing and kinds

Touched symbols are paired in this order:

1. **Same id at both sides.** The kinds are what differs:
   - `MOVED`: another file.
   - `VISIBILITY`: the modifiers.
   - `ANNOTATIONS`: the annotations, ignoring their order.
   - `SIGNATURE`: the declared shape from the index's signature (return type, field type, parameter types, type kind and type parameters, ignoring modifiers and parameter names), or the source between the parameters and the body (throws), or between a type's name and its body (extends, implements, record components).
   - `BODY`: the normalised body, which is the code from the opening brace, or a field's initialiser.
   - When none of these differ, a change to comments or Javadoc counts as `BODY`, and so does a declaration whose source can't be read (over 4 MiB). A change of formatting alone drops the symbol.
2. **`SIGNATURE`:** a removed and an added member of the same type and name, touched by the same hunk. A changed parameter list changes the id (DESIGN §9.3), so a parameter type change is one change with both ids.
3. **`RENAMED`:** a removed and an added method of the same type and parameters, with another name and an equal normalised body.
4. **`MOVED`:** a removed and an added member with the same name and parameters under another type, or a type with the same simple name under another package, with an equal normalised body.
5. What is left is `ADDED` or `REMOVED`.

Passes 2 to 4 also add whatever else differs, such as `BODY`, `VISIBILITY` and `ANNOTATIONS`. Each takes base symbols in id order and prefers a head symbol that shares a hunk.

Normalised means comments dropped and whitespace squeezed outside string literals. A type's text leaves out its named members, so adding a method changes the method and not the class.

### Layer rules

`LayerRules` reads `src/main/resources/analyse/changes/layers.json`:

- **`layers`:** ordered rules, each with a name, a weight for the risk formula (DESIGN §6.6) and its path globs. `testOnly` and `docsOnly` mark the layers the risk formula discounts. The first rule with a matching glob wins, so the order is part of the rules:
  1. `generated`
  2. `tests` (test-only)
  3. `docs` (docs-only)
  4. `build` (`BUILD`, `*.bzl`, `maven_install.json`, `package.json`)
  5. `migrations`
  6. `frontend` (`firewatch/`)
  7. `graphql`
  8. `rest`
  9. `dao` (with SQL)
  10. `services`
  11. `model`
  12. `config`
- **`fallback`:** the layer of a path no rule matches (`other`).
- **`references`:** skill references with their path globs. Every matching rule applies.

**Globs:**

- A glob without `/` matches the file name in any directory, such as `*Test.java` or `BUILD`.
- One with `/` matches the whole path.
- `**/` matches zero or more directories, `*` and `?` stay within one segment, and `[0-9]` is a character class.

**To change the rules,** edit `layers.json`, keeping the most specific rules first, then add a case to `LayerRulesTest` for the paths the change is meant for. `ChangeAnalyser(LayerRules)` takes other rules, built with `LayerRules.parse`.
