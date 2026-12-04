# workflows

Job handlers that combine modules: sync, review, export, index, analyse, overlay-apply. PR snapshot store.

- **Public API:** `dev.joao.skeptic.workflows`. Everything under `dev.joao.skeptic.workflows.internal` is private to this module.
- **May depend on:** core, cli, git, store, reviewfile, findings, index, graph, analyse, overlay, ai, mcp, jobs.
- **Test:** `CI=true ./gradlew :workflows:check`
