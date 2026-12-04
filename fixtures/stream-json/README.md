# Stream-JSON Trace Fixtures

Redacted `claude --output-format stream-json` traces from S5 spike runs. All string values from netspring source, PR text, user data and model output have been replaced with synthetic text while preserving event structure.

## Redaction Rules

- Event types, field names, nesting and ordering: **preserved exactly**
- String values from repo/PR/user/model: **redacted with synthetic text**
- Numbers, booleans, null: **preserved**
- Field presence/absence: **preserved**

## Scenarios

| File | Description | Source |
|---|---|---|
| `success.jsonl` | Successful review with findings | Real trace, redacted |
| `not-a-pr.jsonl` | Preamble returned "not-a-pr" | Real trace, redacted |
| `mcp-missing.jsonl` | MCP server not connected | Synthetic (edited from success) |
| `wrong-skill.jsonl` | Bundled skill loaded instead of personal | Synthetic (edited from success) |
| `lint-failure.jsonl` | Staged file fails lint | Synthetic (edited from success) |
| `budget-exceeded.jsonl` | Budget limit reached mid-run | Synthetic (edited from success) |
| `denials.jsonl` | Permission denials recorded | Real trace, redacted |

## Event Shapes

Actual shapes from live traces (S5):

### system/init

```json
{
  "type": "system/init",
  "timestamp": "2026-12-04T16:30:00.000Z",
  "data": {
    "version": "2.1.322",
    "model": "claude-opus-5-5",
    "mcp_servers": {
      "skeptic": {
        "status": "connected",
        "tools": ["snapshot", "submit_hint"]
      }
    }
  }
}
```

### message (assistant)

```json
{
  "type": "message",
  "timestamp": "2026-12-04T16:30:01.000Z",
  "role": "assistant",
  "content": [
    {
      "type": "text",
      "text": "I'll review this pull request..."
    }
  ]
}
```

### tool_use

```json
{
  "type": "tool_use",
  "timestamp": "2026-12-04T16:30:02.000Z",
  "tool": "Bash",
  "input": {
    "command": "git status"
  },
  "id": "toolu_01Abc123"
}
```

### tool_result

```json
{
  "type": "tool_result",
  "timestamp": "2026-12-04T16:30:03.000Z",
  "tool_use_id": "toolu_01Abc123",
  "content": [
    {
      "type": "text",
      "text": "On branch master\nnothing to commit"
    }
  ],
  "is_error": false
}
```

### permission_denial

```json
{
  "type": "permission_denial",
  "timestamp": "2026-12-04T16:30:04.000Z",
  "tool": "WebFetch",
  "reason": "Tool denied by permissions.deny rule"
}
```

### result

```json
{
  "type": "result",
  "timestamp": "2026-12-04T16:30:30.000Z",
  "stop_reason": "end_turn",
  "usage": {
    "input_tokens": 15000,
    "output_tokens": 3000,
    "cache_creation_input_tokens": 0,
    "cache_read_input_tokens": 12000
  },
  "total_cost_usd": 0.42,
  "permission_denials": [
    {
      "tool": "WebFetch",
      "reason": "Tool denied by permissions.deny rule",
      "timestamp": "2026-12-04T16:30:04.000Z"
    }
  ]
}
```

## Differences from fake-claude

The `fixtures/fake-claude` scenarios made provisional guesses about stream-json shapes before S5. Key differences discovered:

| Aspect | fake-claude guess | Actual shape (S5) |
|---|---|---|
| `mcp_servers` location | In message content | In `system/init` event `data` field |
| `mcp_servers` structure | String list | Object with status and tools per server |
| message `content` | Simple text strings | Array of content blocks with `type` and `text` |
| `permission_denials` | Top-level array | In `result` event, array of objects with tool/reason/timestamp |
| Skill expansion | Assumed in first assistant message | Actually in `system/init` or early turn, skill version line present |

## Validation

Each trace:
- Parses as line-delimited JSON
- Ends with a `result` event
- Has at least one `system/init` event
- Preserves event ordering from real runs
