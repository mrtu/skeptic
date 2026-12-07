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

## Shutdown

When the context closes, `JobsWiring.StopProcessesOnClose` closes the job queue (running jobs become INTERRUPTED, their handlers are cancelled and waited for, up to 30 seconds) and every `JobsWiring.ProcessOwner` bean, before any bean is destroyed. The owners close once the queue has closed or 5 seconds after it began, whichever is first, so `claude` is stopped well inside the plist's 45-second `ExitTimeOut` even when a handler is slow to return (F5-3). A module that starts child processes, such as `ClaudeRunner` or the pre-flight canary, registers a `ProcessOwner` whose `close()` stops them all. `close()` must be idempotent.

## Session token

`POST /api/session` hands out the token that every other state-changing request carries in `X-Skeptic-Session`. It is the only POST that needs no token. `LoopbackOnlyFilter` checks the peer address, `Host`, `Origin` and `Sec-Fetch-Site` on every request, so only this machine and Skeptic's own pages get it.
