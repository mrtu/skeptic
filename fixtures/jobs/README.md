# jobs fixtures

- `trace-steps/<trace>.jsonl`: the live agent view's steps (UX-4) that `TraceSteps` builds from each recorded trace in `fixtures/stream-json/`, one job event per line (`type`, `summary`, `detail`). `TraceStepsGoldenTest` compares against them and writes a missing one, failing once so that a new trace's steps are read before they are kept. The traces redact `tool_result` ids (`toolu_test_456`), so their results don't link to the `tool_use` before them.
