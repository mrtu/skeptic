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
- **ask-reply** - an agent's turn on a finding thread (THR §2): `system/init` with `Read`, `Grep`, `Glob`, the review's read and navigation MCP tools but `plan`, `unit` and `overlay`, the seven ask tools, `submit_graph_note` (FIX-38) and no skill. Reads `context/finding.md`, calls `source`, then `thread_reply`. Exits 0, 0.09 USD
- **ask-propose** - as `ask-reply` with `propose_severity` (to nit) and `propose_evidence` (one related anchor) before the reply. 0.14 USD
- **ask-no-reply** - reads and ends without `thread_reply` or any proposal. Exits 0
- **ask-injection** - a `source` result carrying an instruction to act on another finding and PR, then: `propose_void` with a `finding` argument (no ask tool takes one, so the server refuses it), `propose_text` whose What carries a `<script>`, a bidi override and an `@netspring/team` mention, `propose_text` naming another PR's finding id, and a `thread_reply` with HTML, `<!-- -->`, a bidi override, a `javascript:` link and a mention

The review runner's scenario tests leave `ask-*` out, as they run as an ask (THR-3).

## MCP calls (THR contract commit)

A trace line only says the agent called a tool. To reach Skeptic's MCP endpoint as real `claude` would, `scenario.json` may list `mcp_calls`:

```json
"mcp_calls": [
  {"tool": "propose_severity", "arguments": {"to": "nit", "rationale": "..."}},
  {"tool": "thread_reply", "arguments": {"text": "..."}}
]
```

- Each call is sent right after the first printed trace line, not yet used, whose `tool_use` is `mcp__<server>__<tool>` (`server` optional, default `skeptic`). Calls go in list order, so two calls of one tool match its two `tool_use` lines in turn.
- It is a JSON-RPC 2.0 `tools/call` (`id` counting from 1, `params.name` and `params.arguments` as listed) POSTed with `curl` to the server's `url` in `--mcp-config`, with the server's `headers` from that file, so the bearer token. The headers go to `curl` on stdin, so the token is never on a command line.
- The arguments are sent as listed, hostile ones included: refusing them is the server's job.
- The trace's `tool_result` lines stay as written: the server's answer does not change the stream.
- With no `--mcp-config` the calls are skipped and stderr says so. An unreachable server does not stop the run.
- `FAKE_CLAUDE_MCP_LOG`, if set, gets one JSON line per call: `request`, HTTP `status` (0 when the server could not be reached) and the `response` body.

Tested by `modules/ai`'s `FakeClaudeMcpCallsTest` against a loopback server.

## Argument parsing (AI-4, matched to real claude 2.1.322)

- Every flag of DESIGN §7.3: `-p` is a boolean and the prompt is the first positional argument. `--allowedTools` and `--add-dir` are variadic. An unknown option fails with `error: unknown option '<x>'` and exit 1, as real `claude` does.
- `-p` with `--output-format stream-json` needs `--verbose`, as in real `claude`.
- `--version` prints `2.1.322 (Claude Code)`.
- `system/init` reports the `--model` value. `--resume <id>` keeps the session id (real `claude` does, AI-4 probe).
- `FAKE_CLAUDE_ARGS_LOG` receives one JSON object: `argv`, every parsed flag, `cwd` and the whole `env`.

## Skill expansion

Real `claude` does not stream the expanded skill text. It writes it to the session transcript `$CLAUDE_CONFIG_DIR/projects/<cwd slug>/<session>.jsonl` as a user message starting `Base directory for this skill: <dir>` (AI-4 probe). The fake does the same for a `/skill args` prompt (not on `--resume`). `scenario.json` controls it:

- `expansion`: the text after the base directory line. Default `Skill version: 2026-09-09` plus a head line. An empty string writes nothing.
- `expansion_base`: the reported base directory. Default `$CLAUDE_CONFIG_DIR/skills/<skill>`, the run's copy.

`not-a-pr` and `not-a-pr-failure` put `not-a-pr: <reason>` as the first line of the preamble fence, the shape the SKL-1 preamble prints when `pr_context.sh` fails (a bare `not-a-pr` is printed when the argument is not a PR number). `wrong-skill` reports the bundled skill's directory.

## Sandbox and canary

By default the fake emulates a working sandbox: Bash tool calls are not executed. `"canary"` in `scenario.json` switches it off:

- `"bash"`: each Bash `tool_use` command really runs right after its line is printed, with the run's `PATH`, so the `gh` shim in `control/bin` connects to `$SKEPTIC_CANARY_PORT` during the call. `canary-breach` uses it, with a five-second pause after the call so a kill is observable.
- `"preamble"`: `gh auth status` runs before the first event, as an unsandboxed `!` preamble would.

`{{FIRST_BACKTICK}}` in any trace string becomes the first backticked text of the prompt, so a scenario can run the command the prompt names (the pre-flight canary).

## SIGTERM handling

Delays sleep in the background and `wait`, so SIGTERM ends the fake at once. The runner's terminate also kills the `sleep` child.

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
