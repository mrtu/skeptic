# store

SQLite data sources (WAL, one connection), per-module Flyway migrations, `TestDatabase`.

- **Public API:** `dev.joao.skeptic.store`. Everything under `dev.joao.skeptic.store.internal` is private to this module.
- **May depend on:** core.
- **Test:** `CI=true ./gradlew :store:check`
