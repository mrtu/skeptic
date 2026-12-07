# cli

`ProcessRunner` implementation, `GitHubCli` and `LinearCli` with read-only verb allow lists, pre-flight checks.

- **Public API:** `dev.joao.skeptic.cli`. Everything under `dev.joao.skeptic.cli.internal` is private to this module.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :cli:check`

## Process output cap (core.process and cli, FIX-1)

Documented here because `modules/cli/README.md` and `core` are outside FIX-1's paths.

`ProcessRunner.run` reads stdout and stderr concurrently, each into a buffer capped at `ProcessSpec.maxOutputBytes()` (default `ProcessSpec.DEFAULT_MAX_OUTPUT_BYTES`, 64 MiB, set with `ProcessSpec.Builder.maxOutputBytes`). When a stream would exceed it, the runner keeps the first `maxOutputBytes` bytes, stops reading, terminates the process tree (SIGTERM, then SIGKILL after 5 s) and returns a `ProcessResult` with `truncated()` set. A truncated result never `succeeded()`, whatever the exit code. Output of exactly the cap is not truncated. Stdout redirected with `stdoutToFile` is not capped. `start` ignores the cap, since its caller reads the streams. `JdkProcessRunner` writes stdin bytes on their own thread, so a process that writes before it reads cannot deadlock with it. `ScriptedProcessRunner` applies the same cap to scripted answers, and `ProcessRunnerContract` checks both.

## Tree kill (FIX-7, F1-4)

`terminate`, a timeout and an overflow all stop the same tree: the root and the descendants `ProcessHandle.descendants()` lists when termination starts, found by parent pid. This is not a POSIX process group, whatever the core Javadoc says. Each gets SIGTERM. Once the grace has passed (5 s for `run`, the caller's for `terminate`), every one of them still alive gets SIGKILL, whether or not the root exited, so a child that ignores SIGTERM dies even when its parent obeyed. Descendants a still-living root started during the grace are killed too. A process that left the tree before termination started (a double fork whose middle process exited) is not found. `JdkProcessRunnerTest` covers the stubborn child for `terminate`, for a timeout and for the kill itself.
