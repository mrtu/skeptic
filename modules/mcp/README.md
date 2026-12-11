# mcp

MCP tool handlers and token scoping (DESIGN §8). The transport lives in `app`.

- **Public API:** `dev.joao.skeptic.mcp`. Everything under `dev.joao.skeptic.mcp.internal` is private to this module.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :mcp:check`

## Components

### Authentication (`mcp.auth`)
- `BearerToken` - 256-bit bearer token, base64url-encoded, never logged
- `TokenIssuer` - issues and validates tokens scoped to review jobs (`issue`, `validate`, `revokeAll`) or to one finding of an ask job (`issueAsk`, `validateAsk`, `revokeAsk`, THR-3). A token resolves to a `ReviewScope` or an `AskScope`, never both: `validate` never answers an ask token, `validateAsk` never a review token, and `resolve` gives a `TokenScope.Review` or `TokenScope.Ask` for the transport to route by. `revokeAll` and `revokeAsk` each revoke their own kind only. The ask methods default to refusing (`UnsupportedOperationException`) and knowing no ask token, so an issuer written before THR-3 keeps compiling and fails closed
- Implementation stores SHA-256 hashes, never raw tokens
- Constant-time lookup, expiry support, revocation

### Tool Registry (`mcp.read`)
- `ToolRegistry` - registers tools with schemas and handlers
- `ToolHandler` - functional interface for tool implementations  
- `ToolResult` - success with data or error the agent can read
- Schema validation using networknt/json-schema-validator
- Arguments validated before handlers run
- `call` never throws: a handler exception becomes `internal_error`, whose text says nothing of the exception (it is logged)
- One output budget for every tool, read and submission alike: `ReadTools.createRegistry(..., outputBudgetBytes)`, 64 KiB by default, at least 4 KiB. Lines over 2,000 characters are cut with `… [line cut: N more characters]`, then trailing array items are dropped and long texts cut at a line boundary until the serialised output fits. When only a lone array item or an object outside any array is left too big, it becomes a stub (F3-3, F3-4): its first fields stay while they take at most 1 KiB (a fact keeps `id`, `kind`, `title`), arrays and objects in it are emptied, and a `_cut` field says so. The deepest object whose removal is enough is chosen, so a fact's payload becomes the stub before the fact. Required fields are never removed. A trimmed output gets a `_trimmed` note, and its `truncated` flag, when the tool has one, is set. Errors are fitted too: details are cut first, then the message, since both can echo the agent's input
- The tool definitions come from one loader, `internal.schema.ToolContract`, shared by `ReadTools` and `SubmitTools`

### Read Tools

Implemented in `mcp.internal.read.handlers`:

- `github_pr` - PR metadata from sync snapshot. CI statuses are compared case-insensitively (`pr_context.sh` upper-cases them)
- `github_threads` - review threads and comments. A PR-level thread has no `path` or `line`
- `github_checks` - CI check runs. `status` is `completed` or the pending state, `conclusion` the lower-cased result, empty while pending
- `ci_log` - log excerpts from failing checks. `truncated` is set only when the output budget cut the excerpt. Sync records no excerpts yet, so a check without any gets `recorded: false` and a `note` saying the log is unknown, not empty (F2-3, contract text and schema updated)
- `linear_issue` - stubbed as not available (waiting for port method)
- `facts` - facts pack with optional kind filter. Kinds use the contract's names (`file-class`), and `payload` is always an object: non-object JSON is wrapped as `{"value": ...}`, text that is not JSON as `{"raw": "..."}`
- `source` - file lines at BASE or HEAD with range support. A final newline ends the last line. A `from` past the end is `invalid_range`
- `grep` - git grep at BASE or HEAD with glob filter. The pattern goes to git as given and git judges it (F3-1, the hand-written `EreCheck` is gone): a pattern git refuses is `invalid_pattern` with git's own reason, a pathspec it refuses is `invalid_glob`, and a search that could not run (an unknown commit, a corrupt object, a timeout) is `unavailable`, never an empty list
- `history` - git log and blame summary

All tools:
- Validate paths (refuse `..` segments, absolute, option-like, control characters, Unicode line and paragraph separators, bidi controls, zero-width and other format characters, F3-6). A backslash is an ordinary character, as in `RepoPath` (F1-1), and `a..b` is a name, not a parent reference
- Return untrusted text as data fields, never interpolated
- Fit the registry's output budget
- Scoped to job's PR and pinned commits via ReviewScope. The snapshot and facts tools read the pinned head only: when it has no snapshot or facts pack they return `not_found`, never another head's data

## Security

- Tokens stored as SHA-256 hashes
- Path validation prevents traversal
- Option injection prevented (refuse args starting with -)
- Untrusted text from PR/threads/logs returned as data, never as instructions
- Schema errors become tool errors, never exceptions

## Security notes

- Scoping is structural: the app resolves the bearer token to a `ReviewScope`, and every tool reads the PR and commits from the scope. No tool accepts a PR number or commit in its arguments, and the schemas set `additionalProperties: false`. `TokenScopingTest` covers it end to end.
- Tokens are stored as SHA-256 of the token text (not of the decoded bytes, which would accept several spellings of one token).
- `source`, `grep` and `history` read git objects at the scope's commits, never the working tree, so a committed symlink is only its target text and cannot escape the repository.
- The `validation` block inside each contract input schema is enforced by `ToolRegistryImpl.validateCustomConstraints` after JSON Schema validation (which ignores it as an unknown keyword). Field paths may be nested (`anchor.side`, `anchors[].side`), and an unknown rule fails closed. Errors use code `validation_error`.
- `source` refuses blobs over 2 MiB with `too_large`, and `history` omits blame for them. Blobs are read through `internal.read.Blobs`, which asks for the size first when the git port offers a size lookup, so a large blob is refused before it is read.

## Submission and proposal tools (MCP-2)

- `submit.SubmitTools.register(registry, submissions, proposals, git, diffs, mapper[, overlayTools])` adds `submit_finding`, `submit_disposition` and `submit_hint`, and the `overlay_*` tools only when the overlay flag is on (off until M4).
- Handlers reach only `SubmissionSink`, `ProposalSink` and git `blob`/`diff`. A rejection is a successful call with `status: "rejected"` and fix-it messages. Schema and `validation` block failures stay registry tool errors.
- Anchors: BASE means the merge-base. Quoted text must match exactly. The primary anchor must touch an added or removed line unless `introduced=pre-existing`. Binary files and files over 2 MiB can't be anchored.
- The PR diff is computed once per (base, head) and shared by every call of the tools one `register` call adds (`internal.submit.DiffCache`, 8 entries, least recently used evicted). A failed diff is remembered for a minute and rethrown without running git again (F3-2), so a 30 s timeout is not repeated by each anchored call. Unknown commits, a diff timeout and a diff over git's 16 MiB cap read as `unavailable`, whose message says a call within the minute gets the same answer. Any other exception is the registry's `internal_error`.
- Paths with control characters, line separators, bidi controls or zero-width characters are rejected with a fix-it message that names the code point, not the path, and paths in messages are JSON-quoted like other untrusted text.
- `overlay_learn` files and `overlay_flow` step files must exist at HEAD or BASE. A flow step (in `submit_finding` or `overlay_flow`) that names only a symbol is checked for form, not resolved: there is no symbol port yet.
- Stored strings are bounded by `maxLength` rules in the contract's `validation` blocks. One job may store at most 100 hints (`internal.submit.HintQuota`) and 200 distinct findings (`internal.submit.FindingQuota`, a resubmitted id takes no slot), counting only what the sink accepted (F3-5). Each job's counts start from `submit.StoredCounts`, passed to the eight-argument `SubmitTools.register`, so a restart and a resume do not give the job a fresh allowance. The store behind `SubmissionSink` has no count yet, so the app passes `StoredCounts.NONE` and the caps hold within one process until it has one (requested from the coordinator and FIX-9).
- Tokens: `auth.TokenIssuers.inMemory()` is the issuer the app uses. Validity is measured on `System.nanoTime()`, the source the runner measures a run's maximum duration on, so a Mac that sleeps mid-review keeps both its run and its token (X4-1). `/mcp` (APP-5) speaks the stateless protocol revision 2026-07-28 that claude CLI 2.1.322 uses.

## Navigation tools (MCP-3)

`NavTools.register(registry, intel, facts, git, mapper)` registers `symbol`, `definition`, `callers`, `callees`, `overrides`, `paths_to_entry_points`, `call_graph_diff`, `compile_errors` and `tests_for`. A seven-argument form also takes an `Optional<CompileErrorSource>` (without one, `compile_errors` answers `not_available`) and a flag for `plan`, `unit` and `overlay`, which is off by default. While it is off they answer `not_available` and read nothing.

- **Scoping:** the commit comes only from the token's `ReviewScope`. `side` picks the base (the merge-base) or the head, which is the default. `call_graph_diff` and `compile_errors` always compare exactly that base and head. No argument can name a commit.
- **Index not ready:** a commit that has no index, or is still indexing, or failed, is an error (`not_indexed`, `indexing`, `index_failed`) that names the side and the commit and says "This is not an empty result". `CodeIntel` is not called for it. `tests_for` with no index at head falls back to matching test files by name, flagged `byName: true`.
- **Results:** every call site carries `confidence` and `via`, and dispatch and name-based edges have a `note`. Empty callers and paths come with `emptyReasons`: reflection, Spring wiring, and unresolved types with the commit's resolution rate. Cut results carry `truncated` and a `note`. An unknown symbol is an `unknown_symbol` error, never an empty list.
- **Compile errors:** an error is new at head when its file and message are not at the base. At most 5,000 are read per commit. With a path, only that file's errors are read at either commit, through `core.code.CompileErrorSource.errors(commit, path, limit)` (M3-4). `mcp.nav.CompileErrorSource` is the earlier form without a path, kept for its callers: it extends the core port and filters in memory unless it overrides the path method.
- **Cut lists:** `callees` and `overrides` set `truncated` with a note when `CodeIntel` cut them at its result limit (M3-2).
- **One snapshot per call:** each handler runs inside one `CodeFacts.snapshot`, reading its gate, its lookups and its `CodeIntel` queries (through `CodeIntel.reading`) on one connection, so a re-index or a prune between them can't turn a ready commit into `unknown_symbol` or an empty list (F18-1). `compile_errors` reads the snapshot's own compile errors (`CodeFacts.compileErrors()`) when its facts hold them, so it never waits for a second read connection while it holds one (wave M3b review, N20-1). `tests_for` checks its thread's interrupt in its reference loop too (N20-2), and the graph's searches stop at `GraphLimits.maxTime` (20 s), `truncated`.
- **Busy index:** when every read connection stays busy past the pool's timeout, every navigation tool answers `index_busy`, which says to try again and that it is not an empty result (APP4-1).
- **Skipped files:** when the index skipped source files, the empty-result reasons say how many and that calls made from them are missing (F15-4). `callers`, `paths_to_entry_points`, `tests_for` and `call_graph_diff` also add a note when a list that is not empty may be incomplete for it (F18-3).
- **Entry point coverage:** while the index records only `main` entry points, `paths_to_entry_points` says GraphQL, REST and the other server entry points are missing, and that `@Test` methods count as tests (APP4-2). Tests by annotation come from `core.code.TestAnnotations`, shared with `graph`.
- **`tests_for`:** `testsFrom` says what counted as a test. `entry_points` when the index has `TEST` entry points, else `test_annotations` (methods annotated `@Test`, `@ParameterizedTest`, `@RepeatedTest`, `@TestFactory` or `@TestTemplate`, read from the stored annotations), else `file_names` when no annotated test reaches the symbol or head has no index (M3-1), or the path is a `.java` file the index has no symbol for, with the skipped count (F18-2). A file listing with no Java file is `unavailable`, never an empty list, since `GitObjects.files` answers empty when `git ls-tree` fails (M3-3).
- **Whole-commit diff before the snapshot:** `call_graph_diff` without a symbol, both commits ready, first asks the root `CodeIntel` outside any snapshot, so a call waiting for a parallel one of the same pair holds no read connection. The handler's own call in its snapshot then answers the kept diff (wave UXa review, F22-4). A cut diff of one symbol says to read its callers and callees, not to pass a symbol.
- **`definition` just after a name:** the id comes from `CodeIntel.target`, which follows the end-of-name rule, so a caret just after a library method's name answers it with the reference's confidence, never `not_found` (F22-6).
- **`paths_to_entry_points` order:** entry points that are not tests come first, each group shortest first, so the output budget, which drops items from the end, never drops a `main` behind hundreds of tests (F22-7).
- **`tests_for`** checks the interrupt for every reference it follows, so a timed-out call stops there and gives its reader back.

## Ask tools (THR-3)

The tools of an agent's turn on one finding (`docs/design/finding-threads.md` §2.3). `ask.AskTools.createRegistry(scope, sink, sources, mapper, outputBudgetBytes)` returns an `AskToolRegistry` bound to one `AskScope`, built once per ask job.

- **Tool set:** `AskTools.TOOLS`, 25 tools: the read and navigation tools a review has (`AskTools.READ_TOOLS`, all but `plan`, `unit` and `overlay`) and `AskTools.ASK_ONLY_TOOLS`, `thread_reply` and the six `propose_*` (the contract's tools of kind `ask`). No `submit_*`, no `overlay_*`. The set is checked against the contract when the registry is built, and against the `system/init` of fake-claude's `ask-*` scenarios in the tests.
- **Bound scope:** the registry's handlers are closed over its `AskScope`. `call(scope, tool, args)` with any other scope answers `forbidden` and reaches no handler, so a router that looked up the wrong registry fails closed. The read and navigation tools get `AskScope.readScope()`: the same PR and commits, no previous ids. An unknown tool name is `tool_not_found` with the name JSON-quoted.
- **No pointing elsewhere:** no ask tool's input schema has a property that could name a finding, PR, commit or job, at any depth, and every object refuses unlisted properties (`AskSchemaTest`). A `finding` argument is `invalid_input` before any handler.
- **Handlers** (`internal.submit.AskHandlers`) write only to the `AskSink`. `thread_reply` passes the text as given, the sink stores it (control characters aside) and the result is `{status, id}`, never an echo. `propose_evidence` and `propose_anchor` check each anchor as `submit_finding` does (`AnchorChecker`, the role fixed by the tool: `RELATED` evidence, a `PRIMARY` new anchor): the side's commit from the scope (BASE is the merge-base), the exact quoted lines, no binary file, nothing over 2 MiB, paths JSON-quoted in messages. The primary-in-diff rule of `submit_finding` does not apply, since a proposal has no `introduced` (a finding may be pre-existing). One `DiffCache` per registry. An anchor that does not check is a `rejected` result and never reaches the sink. A sink refusal is a successful call with `status: "rejected"` and the sink's own fix-it text, so the sink's caps (five proposals, one per kind) and rules (field markers, other PRs' ids, void only when open, reopen only when closed) reach the agent word for word.
- **Validation block:** `ToolRegistryImpl` gains `minProperties` (`propose_text`'s `fields`). A reply over 4,000 code points is `validation_error`.
- **What the transport does (THR-5):** resolve the bearer token with `TokenIssuer.resolve`, send a `TokenScope.Review` to the review registry and a `TokenScope.Ask` to that job's `AskToolRegistry`, list tools and schemas from the registry it routes to, and revoke with `revokeAsk` when the job ends.
