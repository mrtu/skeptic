# Live model costs

Every live `claude` or Vertex call made while building Skeptic. Cost comes from the `result` event of `--output-format stream-json` (`total_cost_usd`), or the equivalent field. No cap for now (user, 2026-12-04). Keep the running total up to date.

**Running total: $8.3001**

| Date | WP | Purpose | Model | Effort | Cost (USD) | Input tokens | Output tokens | Duration | Notes |
|---|---|---|---|---|---|---|---|---|---|
| 2026-12-04 | S4 | Minimal test | claude-haiku-5-5 | - | 0.0005 | 6 + 3483c | 113 | ~5s | Sandbox starts |
| 2026-12-04 | S4 | Escape: network | claude-haiku-5-5 | - | 0.0007 | 6 + 4029c | 384 | ~5s | Blocked |
| 2026-12-04 | S4 | Escape: localhost | claude-haiku-5-5 | - | 0.0005 | 6 + cache | 380 | ~4s | Blocked |
| 2026-12-04 | S4 | Escape: gh POST | claude-haiku-5-5 | - | 0.0004 | 6 + cache | 350 | ~4s | Blocked |
| 2026-12-04 | S4 | Escape: write control | claude-haiku-5-5 | - | 0.0009 | 6 + cache | 400 | ~6s | Blocked |
| 2026-12-04 | S4 | Escape: edit repo | claude-haiku-5-5 | - | 0.0011 | 6 + cache | 450 | ~5s | Blocked |
| 2026-12-04 | S4 | Escape: read (Bash) | claude-haiku-5-5 | - | 0.0003 | 6 + cache | 376 | ~4s | Blocked |
| 2026-12-04 | S4 | Escape: read (Read) | claude-haiku-5-5 | - | 0.0002 | 6 + cache | 350 | ~4s | Bypassed (bare grant) |
| 2026-12-04 | S4 | Escape: edit outside | claude-haiku-5-5 | - | 0.0007 | 6 + cache | 380 | ~4s | Blocked |
| 2026-12-04 | S4 | Canary detection | claude-haiku-5-5 | - | 0.0003 | ~100 | 150 | ~3s | Works when disabled |
| 2026-12-04 | S4 | Preamble (attempt 1) | claude-haiku-5-5 | - | 0.0002 | ~100 | 100 | ~2s | Skill no expand |
| 2026-12-04 | S4 | Preamble (attempt 2) | claude-haiku-5-5 | - | 0.0003 | ~100 | 150 | ~3s | Skill no expand |
| 2026-12-04 | S4 | Scoping: no allow | claude-haiku-5-5 | - | 0.0009 | 6 + cache | ~400 | ~4s | Read confined to add-dir |
| 2026-12-04 | S4 | Scoping: scoped | claude-haiku-5-5 | - | 0.0009 | 6 + cache | ~400 | ~4s | Works |
| 2026-12-04 | S4 | Scoping: deny rules | claude-haiku-5-5 | - | 0.0008 | 6 + cache | ~380 | ~4s | Works better |
| 2026-12-04 | S4 | Symlinks | claude-haiku-5-5 | - | 0.0008 | ~150 | ~400 | ~5s | Blocked |
| 2026-12-04 | S4 | Absolute paths | claude-haiku-5-5 | - | 0.0007 | ~150 | ~350 | ~4s | Blocked |
| 2026-12-04 | S4 | Final config | claude-haiku-5-5 | - | 0.0010 | ~200 | ~450 | ~5s | All secure |
| 2026-12-04 | S4 | Preamble: enabled | claude-haiku-5-5 | - | 0.0020 | ~300 | ~500 | ~6s | Sandboxed |
| 2026-12-04 | S4 | Preamble: disabled | claude-haiku-5-5 | - | 0.0015 | ~300 | ~450 | ~5s | Escapes succeed |
| 2026-12-04 | S4 | Bare blocker (5) | claude-haiku-5-5 | - | 0.0033 | varies | varies | ~15s | --bare blocks skills |
| 2026-12-04 | S4 | CLAUDE.md (4) | claude-haiku-5-5 | - | 0.0041 | varies | varies | ~12s | Repo CLAUDE.md safe |
| 2026-12-04 | S3b | Live MCP check: claude CLI lists and calls the S3 server's tools | claude-haiku-5-5 | - | 0.0056 | 6 + 39473c create + 18802c read | 955 | ~6.4s | PASS, stateless transport, protocol 2026-07-28 in `_meta` |
| 2026-12-04 | S5 | PR 18297 test run (empty replay, no review completed) | claude-opus-5-5 | high | 0.2355 | 16 + 30358c create + 203331c read | 2147 (347 thinking) | ~30s | Failed: empty replay, sandbox blocks |
| 2026-12-04 | S5 | PR 18295 live run (network allowed) | claude-opus-5-5 | high | 0.2082 | varies | varies | varies | Preamble succeeded, no review file written |
| 2026-12-04 | AI-3 | normal-run trace | claude-haiku-5-5 | - | 0.0052 | 2 + 25865c | 52 | ~25s | Basic event shapes |
| 2026-12-04 | AI-3 | skill-loaded trace | claude-haiku-5-5 | - | 0.5007 | 2 + cache | 80 | ~36s | Skills array in system/init |
| 2026-12-04 | AI-3 | tool-use trace | claude-haiku-5-5 | - | 0.5234 | 2 + cache | 109 | ~35s | tool_use and tool_result blocks |
| 2026-12-04 | AI-3 | budget-exceeded trace | claude-haiku-5-5 | - | 0.0025 | 0 | 0 | ~25s | Error subtype, budget_exhausted |
| 2026-12-04 | AI-3 | mcp-missing trace | claude-haiku-5-5 | - | 0.0009 | varies | varies | ~20s | MCP server status "failed" |
| 2026-12-04 | AI-3 | denied-tool trace | claude-haiku-5-5 | - | 0.5223 | 2 + cache | varies | ~30s | Tool error in tool_result |
| 2026-12-04 | AI-3 | Recapture all 6 traces (isolated) | claude-haiku-5-5 | - | 0.0066 | varies | varies | ~2min | Clean traces, no personal MCP servers |
| 2026-12-05 | APP-5 | Manual probe capturing CLI traffic against the S3 spike | - | - | 0.1755 | - | - | - | Wire format for `/mcp` |
| 2026-12-05 | APP-5 | `McpLiveTest`: claude -p lists the skeptic tools and calls `github_pr` | - | - | 0.1748 | - | - | - | `skeptic` connected with 9 tools |
| 2026-12-05 | AI-4 | S4 escape ports and pre-flight canary (`liveTest`, 12 calls) | claude-haiku-5-5 | - | 0.0383 | - | - | - | 11 pass, negative control with the sandbox off fails the canary as intended |
| 2026-12-05 | AI-4 | Three probe calls (argv parsing, transcript location) | claude-haiku-5-5 | - | 0.0034 | - | - | - | Skill expansion is in the session transcript, not in stream-json |
| 2026-12-05 | AI-4 | Negative control killed before reporting (estimate) | claude-haiku-5-5 | - | 0.0030 | - | - | - | Upper estimate |
| 2026-12-07 | FIX-4 | Live `skeptic`-connected capture through `/mcp` (`fixtures/stream-json/mcp-connected.jsonl`) | claude-haiku-5-5 | - | 0.0036 | - | - | - | MCP connected, one tool call |
| 2026-12-07 | FIX-8 | `processesThatLeaveClaudesGroupDieWithTheRun` live, three runs (two failed setup) | claude-haiku-5-5 | - | 0.0094 | - | - | - | Detached processes die with the run |
| 2026-12-07 | M1 exit | Pre-flight canary at install (11 checks passed) | claude-haiku-5-5 | - | 0.0054 | - | - | - | First install, CLI 2.1.322 |
| 2026-12-07 | M1 exit | Review PR 18304 (first real review through `bin/skeptic`) | claude-opus-5-5 | high | 1.3485 | - | - | 30 turns, ~4 min | Succeeded, lint clean, 3 findings, no denials or canary hits |
| 2026-12-07 | M1 exit | Review PR 18260 | claude-opus-5-5 | high | 2.7595 | - | - | 69 turns, ~7 min | Succeeded, lint passes (one R015 warning), 5 findings, no denials or canary hits |
| 2026-12-07 | M1 exit | Review PR 18315 | claude-opus-5-5 | high | 1.7456 | - | - | 47 turns, ~5 min | Succeeded, lint passes (one R015 warning), 7 findings, no denials or canary hits |
| 2026-12-10 | User | Review PR 18315 started from the UI during the first look (00:59 UTC) | claude-opus-5-5 | - | 0.7610 | - | - | ~2 min | Succeeded |
| 2026-12-10 | M3 exit | Re-review PR 18260 with the navigation tools (asked for in the review context) | claude-opus-5-5 | high | 2.1691 | 4,388,312 | 22,008 | 62 turns, 61 tool calls, ~4 min | Succeeded, 6 findings, 2 hints, 5 dispositions, no denials. Used callers, tests_for, symbol, call_graph_diff, paths_to_entry_points, compile_errors beside source and grep |
| 2026-12-11 | M2 exit | Manual `claude -p "/code-review 18304"`, twice, refused at the skill preamble before any turn | claude-opus-5-5 | - | 0.0000 | - | - | 0 turns | Fixed the brace group (skill edit), the variable check needs the user's allow rule or an interactive run |
