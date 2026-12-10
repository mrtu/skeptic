# jobs fixtures

- `trace-steps/<trace>.jsonl`: the live agent view's steps (UX-4) that `TraceSteps` builds from each recorded trace in `fixtures/stream-json/`, one job event per line (`type`, `summary`, `detail`). `TraceStepsGoldenTest` compares against them and writes a missing one, failing once so that a new trace's steps are read before they are kept. The traces redact `tool_result` ids (`toolu_test_456`), so their results don't link to the `tool_use` before them.
- `scenarios/network-lost`: the `success` stream up to its first tool result, then a `result` with `is_error` and
  `API Error: Connection error.`, `total_cost_usd` 0.40, exit 1: a review whose call lost the network.
- `scenarios/network-resume`: the `success` scenario with `total_cost_usd` 0.70, the session's cumulative cost after
  the resume, so a test can check the job is charged 0.70 and not 1.10.
