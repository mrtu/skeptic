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

### Read Tools

Implemented in `mcp.internal.read.handlers`:

- `github_pr` - PR metadata from sync snapshot
- `github_threads` - review threads and comments
- `github_checks` - CI check runs
- `ci_log` - log excerpts from failing checks
- `linear_issue` - stubbed as not available (waiting for port method)
- `facts` - facts pack with optional kind filter
- `source` - file lines at BASE or HEAD with range support
- `grep` - git grep at BASE or HEAD with glob filter
- `history` - git log and blame summary

All tools:
- Validate paths (refuse .., absolute, option-like)
- Return untrusted text as data fields, never interpolated
- Trim output to fit size budgets with clear markers
- Scoped to job's PR and pinned commits via ReviewScope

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
- `source` refuses blobs over 2 MiB with `too_large`, and `history` omits blame for them.

## Submission and proposal tools (MCP-2)

- `submit.SubmitTools.register(registry, submissions, proposals, git, diffs, mapper[, overlayTools])` adds `submit_finding`, `submit_disposition` and `submit_hint`, and the `overlay_*` tools only when the overlay flag is on (off until M4).
- Handlers reach only `SubmissionSink`, `ProposalSink` and git `blob`/`diff`. A rejection is a successful call with `status: "rejected"` and fix-it messages. Schema and `validation` block failures stay registry tool errors.
- Anchors: BASE means the merge-base. Quoted text must match exactly. The primary anchor must touch an added or removed line unless `introduced=pre-existing`. Binary files and files over 2 MiB can't be anchored.
- Tokens: `auth.TokenIssuers.inMemory(clock)` is the issuer the app uses. `/mcp` (APP-5) speaks the stateless protocol revision 2026-07-28 that claude CLI 2.1.322 uses.
