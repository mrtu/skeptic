# app

Spring Boot wiring, configuration, filters, REST, SSE, MCP transport, poller.

- **Public API:** `dev.joao.skeptic.app`. Everything under `dev.joao.skeptic.app.internal` is private to this module.
- **May depend on:** core, cli, git, store, reviewfile, findings, index, graph, analyse, overlay, ai, mcp, jobs, workflows.
- **Test:** `CI=true ./gradlew :app:check`

## Adding module wiring

Each module that needs Spring beans creates one `@Configuration` class under `app/wiring/<Module>Wiring.java` (e.g., `CoreWiring`, `StoreWiring`). The wiring class:

- Exposes the module's public API as beans, using constructor injection.
- May declare `ModuleSchema` beans for database migrations (see `StoreWiring`).
- Uses `proxyBeanMethods = false` for performance.

Example:

```java
@Configuration(proxyBeanMethods = false)
public class MyModuleWiring {
    @Bean
    MyService myService(Clock clock, DataSource dataSource) {
        return new MyService(clock, dataSource);
    }
}
```

## Configuration

Every `skeptic.*` setting binds into `SkepticProperties` and is checked when the app starts: a bad value stops the start with a message that names the property. The sections are `git` (main clone, fetch URL), `sync` (`gh`, `linear`, recorder classpath), `mcp` (request size, call timeout, concurrent calls, calls per token), `review` (claude, model, effort, budget, MCP URL, allowed models, pre-flight at start-up...) and `vertex` (project, region). `SkepticProperties.reviewsDir()` is where reviews are promoted and where sync reads the previous review, so a re-review records `rebase_check.sh` (X1).

`skeptic.index.*` binds into `IndexWiring.IndexProperties`, not `SkepticProperties`, and is checked the same way: `enabled` (absent is on, and `on`, `yes` and `1` are true as the binder reads them, N20-5), `bazel-cache`, `max-heap`, `timeout`, `in-process`, `nightly-at`, `readers` and `read-timeout`.

- **`nightly-at` is UTC** (`03:00` by default): the `Clock` bean is `Clock.systemUTC()`, and the nightly is due at that time by it, also after a sleep (wave M3b review).
- **`readers`** read connections to `index.db`. Absent, it is `skeptic.mcp.max-concurrent-calls` plus 2 (`IndexWiring.READERS_FOR_THE_UI`), so a review's tool calls, each holding one for its whole call, never take them all and the code screen always finds one. A value not above the tool calls is used and logged as a warning (NX-1).
- **A failed index run's log** is kept in `<data dir>/index-logs/<job id>.log`, the newest 10, each at most 4 MiB (N20-6).
- **`GET /api/code/{sha}/file`** never answers 503 for a busy index: git serves the file, with `index.state` `UNKNOWN` (NX-1).
- **`POST /api/jobs` for `INDEX`** needs a head a synced PR pinned or one with an index run (400 `INDEX_NOT_PINNED`), and at most `JobsController.MAX_QUEUED_INDEX` (20) are queued (409 `INDEX_QUEUE_FULL`) (N21-4).
- **Navigation** is on unless `skeptic.features.navigation` is `false`: one predicate (`McpWiring.navigation`) serves the nine tools and names them in the addendum (NX-2).
- **The SPA fallback** forwards `/prs/**`, `/jobs`, `/jobs/**`, `/code/**` and `/dev/**` (the Monaco test page the header links, NC-1).

## Shutdown

When the context closes, `JobsWiring.StopProcessesOnClose` closes the job queue (running jobs become INTERRUPTED, their handlers are cancelled and waited for, up to 30 seconds) and every `JobsWiring.ProcessOwner` bean, before any bean is destroyed. The owners close once the queue has closed or 5 seconds after it began, whichever is first, so `claude` is stopped well inside the plist's 45-second `ExitTimeOut` even when a handler is slow to return (F5-3). A module that starts child processes, such as `ClaudeRunner` or the pre-flight canary, registers a `ProcessOwner` whose `close()` stops them all. `close()` must be idempotent.

## Session token

`POST /api/session` hands out the token that every other state-changing request carries in `X-Skeptic-Session`. It is the only POST that needs no token. `LoopbackOnlyFilter` checks the peer address, `Host`, `Origin` and `Sec-Fetch-Site` on every request, so only this machine and Skeptic's own pages get it.
