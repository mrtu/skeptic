# stream-json fixtures

Redacted `claude --output-format stream-json` traces for AI-3 and AI-4. Recaptured 2026-12-04 by AI-3 using isolated settings per DESIGN §7.3 (total cost $0.0066).

## Traces

| File | Scenario | Model | Cost | Notes |
|---|---|---|---|---|
| `normal-run.jsonl` | Simple text response | haiku | $0.0008 | Basic system/init and result event shapes |
| `tool-use.jsonl` | Tool call with Bash | haiku | $0.0016 | Shows tool_use and tool_result content blocks |
| `skill-loaded.jsonl` | Skill in --tools | haiku | $0.0012 | Skills array populated in system/init |
| `budget-exceeded.jsonl` | --max-budget-usd tiny | haiku | $0.0016 | Subtype error_max_budget_usd, terminal_reason budget_exhausted |
| `mcp-missing.jsonl` | MCP server unreachable | haiku | $0.0005 | MCP server status "failed" in system/init |
| `denied-tool.jsonl` | Tool denied in settings | haiku | $0.0008 | Tool_result with is_error: true |
| `mcp-connected.jsonl` | `skeptic` connected, one MCP tool call | haiku | $0.0036 | FIX-4, 2026-12-07, see below |

`mcp-connected.jsonl` was captured by FIX-4 against APP-5's `/mcp` on the `McpLiveTest` test app (PR A data, not netspring), with the review's `--tools Bash,Read,Grep,Glob,Edit,Write,Skill`, `--setting-sources user`, `--strict-mcp-config` and `dontAsk`. It shows the status string `connected`, tools named `mcp__skeptic__<tool>`, and a string `tool_result` for the MCP call.

**All traces are synthetic test runs (not actual PR reviews).** Prompts were simple commands to capture event shapes cheaply. Captured with:
- Isolated `CLAUDE_CONFIG_DIR` 
- Empty MCP config (or one unreachable server for mcp-missing)
- `--setting-sources user` and `--strict-mcp-config`
- No personal hooks, plugins, or MCP servers

## Observed event shapes

From the AI-3 captures (all fields seen in real output):

- `system/init` carries `mcp_servers` (array of `{name, status, source}`), `tools`, `skills`, `model`, `permissionMode`, `cwd`, `session_id`, and many other configuration fields.
- `system/thinking_tokens` (4 traces) and `system/permission_denied` (`denied-tool.jsonl`) appear alongside the main events. `system/hook_started` and `system/hook_response` were seen in AI-3 captures that ran SessionStart hooks, but no kept fixture has them.
- `assistant` messages have `message.content` as an array of typed blocks: `text`, `tool_use`.
- `user` messages have `message.content` with `tool_result` blocks.
- `result` carries `subtype` (success, error_max_budget_usd, etc.), `terminal_reason`, `num_turns`, `total_cost_usd`, `usage` (with `cache_creation_input_tokens`, `cache_read_input_tokens`, `output_tokens_details.thinking_tokens`), `modelUsage` per model, and `permission_denials` (array).

## Still unseen

- An array-shaped MCP `tool_result` (the parser joins its text blocks, but the connected capture returned a string).
- A full review run ending in a staged review file (blocked on SKL-1 edit 1: the skill hard-codes the `pr-analysis` path).
- An offline run with replay and an `xhigh` effort run.

## Redaction

All traces have been redacted:
- Paths: `/Users/...` → `/path/to/run`
- Session IDs: synthetic `test-session-123`
- Message IDs: `msg_test_123`, `req_test_123`
- UUIDs: `test-uuid-456`
- Timestamps: normalized to `2026-12-04T12:00:00.000Z`
- Project IDs: `cmp-opal-dev-tbon` → `test-project`
- Socket paths: `/tmp/cc-socks/...` → `/tmp/cc-socks/test.sock`

Model outputs are not kept: assistant text, thinking and the result text are replaced with `[redacted model text]` (see Coordinator notes). Tool IDs use `toolu_test_456` prefix.

## Coordinator notes

- Assistant text, thinking and the result's `result` text are replaced with `[redacted model text]`. `RedactionTest` fails on any other assistant text, a `/Users/` path, an email or a worktree name.
- `manifest.json` records the real `StartupAssertions` outcome for the capture settings (skill `code-review`, server `skeptic`, model `claude-haiku-5-5`, `dontAsk`), with the `--tools` of each capture (`capturedTools`) and the exact `skeptic` tool set (`mcpTools`). The AI-3 captures had no `skeptic` server, so they give `MCP_NOT_CONNECTED`. `mcp-connected.jsonl` passes every assertion with the exact tool set (FIX-4).
