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
