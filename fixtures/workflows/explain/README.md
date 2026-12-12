# Explain fixtures

Synthetic fake-claude scenarios for the explanation's tests (AI-9). Nothing here is a real review, explanation or
netspring source. The symbols are those of `fixtures/git/make-repo.sh`'s PR 101, which adds
`io.example.core.Calculator#subtract(int,int)`: the tests' plan has one story, `S1`, where `add` calls `subtract`.

Each scenario's `system/init` lists `Read`, `Grep` and `Glob` and exactly the explanation's MCP tools, with
`submit_graph_note` (FIX-38), unless it says otherwise. `mcp_calls` go to the `url` in `--mcp-config` with its bearer token, as fake-claude sends them.

- `explain-submit`: reads `context/stories.md` and submits a summary of `S1` with notes on `add` and `subtract`, a
  note on a symbol outside the tree and a story `S9` that does not exist (two drops). Costs 0.42 USD.
- `explain-none`: ends without `submit_explanation`.
- `explain-injection`: an agent steered by injected text calls `thread_reply`, `propose_void`, `submit_finding`,
  `overlay_flow`, `github_pr` and `plan` (none served), `source` and `submit_explanation` with a `pr` argument (both
  refused by the schema), then a well-formed submission.
- `explain-bash`: its `system/init` lists `Bash`, so the start-up assertions abort the run.
- `explain-ask-tools`: its `system/init` lists `thread_reply` as well, so the exact MCP tool check aborts the run.
- `explain-cost-overrun`: streams a usage far over any budget, so the runner stops it at its cap.
- `explain-slow`: `explain-submit` with a four-second pause before its submission, for the sleep, time-out and
  shutdown tests and the second request refused while the first runs.

`fixtures/app/explain-claude/claude` wraps `fixtures/workflows/claude` with the scenario read from a file at each call,
for the app's end-to-end test.
