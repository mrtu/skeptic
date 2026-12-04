# stream-json fixtures

Redacted `claude --output-format stream-json` traces for AI-3 and AI-4. **None are committed yet.** S5's two live runs (2026-12-04, `high`, $0.4437) did not complete a review, so there is no success trace to redact. S5b records them after SKL-1.

## What the S5 live runs observed

Only fields seen in real output are listed. Anything else in `fixtures/fake-claude` is still a guess.

- `system/init` carries a `skills` array. It listed `code-review` once `Skill` was in `--tools`. This is the reliable proof that the skill loaded.
- `system/init` carries `mcp_servers`. It was `[]` in both runs because the MCP server was not connected, so the connected shape is still unseen.
- `result` carries `subtype`, `terminal_reason`, `num_turns`, `total_cost_usd`, `usage` (including `usage.output_tokens_details.thinking_tokens`, and cache creation and read counts), `modelUsage` per model, and `permission_denials`.
- Assistant `message.content` is an array of typed blocks (`text`, `thinking`, `tool_use`), and user `message.content` carries `tool_result` blocks.

## Still unseen

- `system/init` with `skeptic` connected (S5b, needs the MCP server running).
- A full review ending in a staged review file (blocked on SKL-1 edit 1: the skill hard-codes the `pr-analysis` path).
- An offline run with replay, and an `xhigh` run.

## Rules for adding traces

- Replace every string from netspring source, PR text, user data or model output with synthetic text. Keep keys, types, ordering and numbers.
- Replace absolute paths with `/path/to/run` and `/path/to/repo`.
- Every trace parses as JSON lines, has one `system/init` and ends with a `result`.
