# mcp

MCP tool handlers and token scoping (DESIGN §8). The transport lives in `app`.

- **Public API:** `dev.joao.skeptic.mcp`. Everything under `dev.joao.skeptic.mcp.internal` is private to this module.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :mcp:check`

## Components

### Authentication (`mcp.auth`)
- `BearerToken` - 256-bit bearer token, base64url-encoded, never logged
- `TokenIssuer` - issues and validates tokens scoped to review jobs
- Implementation stores SHA-256 hashes, never raw tokens
- Constant-time lookup, expiry support, revocation

### Tool Registry (`mcp.read`)
- `ToolRegistry` - registers tools with schemas and handlers
- `ToolHandler` - functional interface for tool implementations  
- `ToolResult` - success with data or error the agent can read
- Schema validation using networknt/json-schema-validator
- Arguments validated before handlers run
- `call` never throws: a handler exception becomes `internal_error`, whose text says nothing of the exception (it is logged)
- One output budget for every tool, read and submission alike: `ReadTools.createRegistry(..., outputBudgetBytes)`, 64 KiB by default, at least 4 KiB. Lines over 2,000 characters are cut with `… [line cut: N more characters]`, then trailing array items are dropped and long texts cut at a line boundary until the serialised output fits. Required fields are never removed. A trimmed output gets a `_trimmed` note, and its `truncated` flag, when the tool has one, is set
- The tool definitions come from one loader, `internal.schema.ToolContract`, shared by `ReadTools` and `SubmitTools`

### Read Tools

Implemented in `mcp.internal.read.handlers`:

- `github_pr` - PR metadata from sync snapshot. CI statuses are compared case-insensitively (`pr_context.sh` upper-cases them)
- `github_threads` - review threads and comments. A PR-level thread has no `path` or `line`
- `github_checks` - CI check runs. `status` is `completed` or the pending state, `conclusion` the lower-cased result, empty while pending
- `ci_log` - log excerpts from failing checks. `truncated` is set only when the output budget cut the excerpt
- `linear_issue` - stubbed as not available (waiting for port method)
- `facts` - facts pack with optional kind filter. Kinds use the contract's names (`file-class`), and `payload` is always an object: non-object JSON is wrapped as `{"value": ...}`, text that is not JSON as `{"raw": "..."}`
- `source` - file lines at BASE or HEAD with range support. A final newline ends the last line. A `from` past the end is `invalid_range`
- `grep` - git grep at BASE or HEAD with glob filter. Unbalanced parentheses or brackets and reversed intervals are `invalid_pattern`
- `history` - git log and blame summary

All tools:
- Validate paths (refuse .., absolute, option-like, control characters)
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
- The PR diff is computed once per (base, head) and shared by every call of the tools one `register` call adds (`internal.submit.DiffCache`, 8 entries, least recently used evicted, failures not cached). Only a diff failure reads as `unavailable`. Any other exception is the registry's `internal_error`.
- Paths with control characters are rejected with a fix-it message, and paths in messages are JSON-quoted like other untrusted text.
- `overlay_learn` files and `overlay_flow` step files must exist at HEAD or BASE. A flow step (in `submit_finding` or `overlay_flow`) that names only a symbol is checked for form, not resolved: there is no symbol port yet.
- Stored strings are bounded by `maxLength` rules in the contract's `validation` blocks, and one job may store at most 100 hints (`internal.submit.HintQuota`).
- Tokens: `auth.TokenIssuers.inMemory(clock)` is the issuer the app uses. `/mcp` (APP-5) speaks the stateless protocol revision 2026-07-28 that claude CLI 2.1.322 uses.
