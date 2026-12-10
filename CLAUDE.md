# Skeptic

Local Spring Boot and React app that reviews netspring PRs with the `/code-review` skill run headless, and shows the findings in a GitHub-like diff. Design: `docs/DESIGN.md`. Plan: `docs/IMPLEMENTATION.md`. Tracker: `docs/WORK.md`.

## Rules

- Read the module's `README.md` and your WP brief (`docs/wp/<ID>.md`) before editing. Edit only the paths in the brief's `owns` list, plus `fixtures/<module>/`. Check with `bin/check-ownership <ID>`.
- `modules/core`, `contracts/`, shared fixtures, `build-logic/`, `settings.gradle.kts` and `gradle/libs.versions.toml` belong to the coordinator. Ask for changes in your report (IMPLEMENTATION §8.4).
- Public API at `dev.joao.skeptic.<module>`, the rest under `.internal`. `@NullMarked` on every package. Records for values, `Optional` for absent values, no nulls across modules.
- Spring only in `modules/app`. Processes only through `ProcessRunner` with argument arrays. Time through `Clock`, IDs through `UlidGenerator`.
- No test may need the network, `gh`, `claude`, Bazel or a netspring clone, unless tagged `corpus`, `skill`, `netspring` or `live`.
- Never read credential files. Never copy real review files or netspring source into the repo. Live `claude` or Vertex calls are allowed without a cap, but record every call's cost in `docs/COSTS.md`.
- British English, short dashes, no semicolons in prose. Commits with `g_commit -m "<WP-ID>: ..."`. No pull requests.

## Commands

- `bin/check` - the merge gate (Gradle check, frontend lint, prettier, ts-lint, tests, OpenAPI lint).
- `bin/build-slot <cmd>` - wrap every Gradle, yarn and `bin/check` run in it (`bin/build-slot bin/check`, `bin/build-slot ./gradlew :app:check`). At most two builds run machine-wide, others wait for a slot.
- `CI=true ./gradlew :<module>:check` - one module.
- `cd frontend && yarn dev:mock` - UI against MSW mocks.

More in `docs/DEVELOPMENT.md`.
