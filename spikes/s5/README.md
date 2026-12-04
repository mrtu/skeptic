# S5 Spike - Headless /code-review with Offline Replay

Proves the user's `/code-review` skill runs headless, offline and sandboxed with the S4 invocation, connected to a minimal `skeptic` MCP server.

## Structure

- `harness.sh` - Main test harness
- `setup_run_dir.sh` - Builds run directory per DESIGN §7.2
- `start_mcp_server.sh` - Starts minimal MCP server
- `create_shims.sh` - Creates gh/linear replay shims
- `runs/` - Per-run directories (temporary, not committed)
- `REPORT.md` - Results and evidence

## Usage

```bash
# Run a single PR review
./harness.sh <pr-number> <effort> [--re-review]

# Examples
./harness.sh 18299 high
./harness.sh 18295 xhigh --re-review
./harness.sh 18294 high
```

## Run Directory Structure

Per DESIGN §7.2:

```
runs/<job-id>/
  control/
    settings.json
    mcp.json
    addendum.md
    bin/gh, bin/linear, bin/canary
    replay/gh.jsonl, replay/linear.jsonl
  config/
    skills/code-review/
  work/
    review/
    tmp/
  repo/           (per-job clone)
  trace.jsonl
```
