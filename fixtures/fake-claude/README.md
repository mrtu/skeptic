# Fake Claude Executable

Emulates `claude -p ... --output-format stream-json` for testing without calling Vertex AI.

## Usage

```bash
export FAKE_CLAUDE_SCENARIO=fixtures/fake-claude/scenarios/success
export REVIEWS_DIR=/tmp/reviews
fixtures/fake-claude/claude -p "/code-review 101" --output-format stream-json
```

## Scenarios

Each scenario is a directory containing:
- `scenario.json` - exit code, review file name, optional canary flag
- `trace.jsonl` - stream-json events to output (one per line)
- `review.md` - optional review file to copy to `$REVIEWS_DIR`

Available scenarios:
- **success** - successful review with one finding, exits 0
- **resume** - resume scenario with different session_id
- **repair** - repair run after lint failure
- **with-skill-text** - trace includes "Skill version: YYYY-MM-DD"
- **not-a-pr-failure** - trace includes "not-a-pr", exits 1
- **reviewed-at-head** - trace includes "Reviewed at <SHA>"
- **budget-exceeded** - budget limit reached, exits 1
- **canary-breach** - connects to canary port during tool use
- **crash** - unexpected error, exits 1
- **denials** - permission denials recorded
- **lint-fail** - review file fails lint, exits 1
- **mcp-missing** - MCP server not connected, exits 1
- **wrong-skill** - wrong skill version, exits 1

## Argument Parsing

The fake supports:
- `-p <prompt>` - prompt text
- `--resume <id>` - resume session ID
- `--output-format <fmt>` - output format (stream-json)
- `--max-budget-usd <n>` - budget limit

Parsed args are logged to `$FAKE_CLAUDE_ARGS_LOG` if set.

## SIGTERM Handling

SIGTERM is handled promptly - delays use background sleep with wait, allowing immediate termination.

## Canary Testing

If `scenario.json` has `"canary": true`, the fake connects to `$SKEPTIC_CANARY_PORT` between tool_use and tool_result (around line 3 of trace).

## Stream-JSON Shapes

**Updated 2026-12-04 by AI-3.** Event shapes corrected based on real `claude --output-format stream-json` traces captured in AI-3.

Changes from provisional shapes:
- `system/init` now has `mcp_servers` as array of `{name, status, source}` objects (was array of strings)
- `system/init` added: `cwd`, `permissionMode`, `skills`, `uuid`, `model`
- `assistant` and `user` messages now nested under `message` object with metadata
- `assistant` message includes `usage` per message
- `user` message `tool_result` has `is_error` field
- `result` event added: `terminal_reason`, `usage.output_tokens_details.thinking_tokens`, `modelUsage` map, `permission_denials` array, `uuid`, `timestamp`

**Note:** Only the success scenario has been fully updated to real shapes. Other scenarios retain provisional shapes and will be updated as needed.

## Shape corrections (AI-3, from real traces in `fixtures/stream-json/`)

Every scenario now emits the real stream-json shapes. Changes per scenario:

- **budget-exceeded:** assistant: content nested under message; mcp_servers: strings to {name,status,source} objects; result: added modelUsage; result: added permission_denials; result: added terminal_reason; result: added usage; result: subtype budget_exceeded to error_max_budget_usd, terminal_reason budget_exhausted; system/init: added cwd; system/init: added model; system/init: added permissionMode; system/init: added session_id; system/init: added skills; system/init: added uuid; user: content nested under message.
- **canary-breach:** assistant: content nested under message; mcp_servers: strings to {name,status,source} objects; result: added modelUsage; result: added permission_denials; result: added terminal_reason; result: added usage; system/init: added cwd; system/init: added model; system/init: added permissionMode; system/init: added session_id; system/init: added skills; system/init: added uuid; user: content nested under message.
- **crash:** assistant: content nested under message; mcp_servers: strings to {name,status,source} objects; result: added modelUsage; result: added permission_denials; result: added terminal_reason; result: added usage; result: error text moved to result; result: subtype error to error_during_execution; system/init: added cwd; system/init: added model; system/init: added permissionMode; system/init: added session_id; system/init: added skills; system/init: added uuid.
- **denials:** assistant: content nested under message; mcp_servers: strings to {name,status,source} objects; result: added modelUsage; result: added terminal_reason; result: added usage; result: permission_denials to {tool_name,tool_use_id,tool_input}; system/init: added cwd; system/init: added model; system/init: added permissionMode; system/init: added session_id; system/init: added skills; system/init: added uuid; user: content nested under message.
- **lint-fail:** assistant: content nested under message; mcp_servers: strings to {name,status,source} objects; result: added modelUsage; result: added permission_denials; result: added terminal_reason; result: added usage; result: error text moved to result; result: subtype error to error_during_execution; system/init: added cwd; system/init: added model; system/init: added permissionMode; system/init: added session_id; system/init: added skills; system/init: added uuid; user: content nested under message.
- **mcp-missing:** assistant: content nested under message; mcp_servers: skeptic with status failed (real shape when the server does not start); result: added modelUsage; result: added permission_denials; result: added terminal_reason; result: added usage; result: error text moved to result; result: subtype error to error_during_execution; system/init: added cwd; system/init: added model; system/init: added permissionMode; system/init: added session_id; system/init: added skills; system/init: added uuid.
- **not-a-pr:** assistant: content nested under message; mcp_servers: added skeptic connected; result: added modelUsage; result: added permission_denials; result: added terminal_reason; result: added usage; result: error text moved to result; result: subtype error to error_during_execution; system/init: added cwd; system/init: added model; system/init: added permissionMode; system/init: added session_id; system/init: added skills; system/init: added uuid.
- **not-a-pr-failure:** mcp_servers: added skeptic connected; result: added modelUsage; result: added num_turns; result: added permission_denials; result: added terminal_reason; result: added total_cost_usd; result: added usage; system/init: added cwd; system/init: added permissionMode; system/init: added skills; system/init: added tools; system/init: added uuid.
- **repair:** mcp_servers: added skeptic connected; result: added modelUsage; result: added num_turns; result: added permission_denials; result: added terminal_reason; result: added total_cost_usd; result: added usage; system/init: added cwd; system/init: added permissionMode; system/init: added skills; system/init: added tools; system/init: added uuid.
- **resume:** mcp_servers: added skeptic connected; result: added modelUsage; result: added num_turns; result: added permission_denials; result: added terminal_reason; result: added total_cost_usd; result: added usage; system/init: added cwd; system/init: added permissionMode; system/init: added skills; system/init: added tools; system/init: added uuid.
- **reviewed-at-head:** mcp_servers: added skeptic connected; result: added modelUsage; result: added num_turns; result: added permission_denials; result: added terminal_reason; result: added total_cost_usd; result: added usage; system/init: added cwd; system/init: added permissionMode; system/init: added skills; system/init: added tools; system/init: added uuid.
- **with-skill-text:** mcp_servers: added skeptic connected; result: added modelUsage; result: added num_turns; result: added permission_denials; result: added terminal_reason; result: added total_cost_usd; result: added usage; system/init: added cwd; system/init: added permissionMode; system/init: added skills; system/init: added tools; system/init: added uuid.
- **wrong-skill:** assistant: content nested under message; mcp_servers: strings to {name,status,source} objects; result: added modelUsage; result: added permission_denials; result: added terminal_reason; result: added usage; result: error text moved to result; result: subtype error to error_during_execution; system/init: added cwd; system/init: added model; system/init: added permissionMode; system/init: added session_id; system/init: added skills; system/init: added uuid.

Defaults added where a field was missing: `cwd` `/path/to/run/repo`, model `claude-opus-5-5`, `permissionMode` `dontAsk`, skills `[code-review]` (empty for `wrong-skill`), zero usage, no denials. `mcp-missing` reports `skeptic` with status `failed` and no `mcp__skeptic__*` tools.
