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

**PROVISIONAL:** All stream-json event shapes in trace.jsonl files are synthetic placeholders pending S5. Real shapes will be captured from actual `claude --output-format stream-json` traces in spike S5 and will replace these fixtures.

The init event shape is based on S4 captures but with synthetic values. Other event shapes (assistant, user, tool_result, result) are approximations and will be replaced.
