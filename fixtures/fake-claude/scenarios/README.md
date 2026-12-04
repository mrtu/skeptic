# Fake Claude Scenarios

SYNTHETIC test scenarios. These are not real recordings. Spike S5 will replace them with actual recordings.

## Scenarios

- **success**: Successful review run
- **not-a-pr**: Invalid PR number
- More scenarios (mcp-missing, wrong-skill, lint-fail, budget-exceeded, crash, denials, canary-breach) to be added

## Event shapes

Based on Claude Code headless/stream-json documentation (https://code.claude.com/docs):
- `system`/`init`: mcp_servers array, tools array
- `assistant`: content with tool_use or text
- `user`: content with tool_result
- `result`: subtype (success/error), total_cost_usd, num_turns, session_id, optional permission_denials array

Note: Some event shapes could not be confirmed from documentation and are approximated.
