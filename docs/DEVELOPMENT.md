# Development

## Toolchain

- JDK 25 from `.sdkmanrc` (`sdk env`). Gradle through `./gradlew`.
- Node from `.nvmrc` (`nvm use`), yarn 1.x.
- python3 for `bin/check-ownership`.

## Build and test

| Command | What it does |
|---|---|
| `bin/check` | Full merge gate |
| `bin/check --all` | Adds the `corpus`, `skill` and `netspring` tagged tests (read files outside the repo) |
| `CI=true ./gradlew :core:check` | One module: compile, tests, Spotless |
| `./gradlew spotlessApply` | Format Java |
| `./gradlew :app:bootRun` | Run the app (builds the frontend) |
| `cd frontend && yarn dev` | Vite dev server against the running backend |
| `cd frontend && yarn dev:mock` | Vite with MSW mocks, no backend |
| `cd frontend && yarn generate:api` | Regenerate TS types from `contracts/openapi.yaml` |

Tagged tests run only through `<tag>Test` tasks, for example `./gradlew :reviewfile:corpusTest`.

## Working on a WP

1. Read `CLAUDE.md`, the brief `docs/wp/<ID>.md` and the module `README.md`.
2. Work in your own worktree and branch. Commit small steps.
3. Use the fakes and contract suites from `testFixtures(project(":core"))`. A real adapter extends the port's contract suite.
4. Before finishing: rebase onto `master`, run `bin/check` and `bin/check-ownership <ID>`.
5. Report what was built, deviations and contract change requests.

The coordinator reviews, merges with `git merge --ff-only`, updates `docs/WORK.md` and pushes to `origin`.

## Layout

- `modules/<name>` - Gradle modules (IMPLEMENTATION §2.2).
- `contracts/` - OpenAPI, MCP tools, settings schema, replay format.
- `fixtures/` - shared test data. `fixtures/<module>/` belongs to that module's WPs.
- `spikes/` - throwaway spike projects with their reports. Not part of the build.
- `docs/wp/` - WP briefs, from `TEMPLATE.md`.

## Build slots

The machine runs many agents, and every Gradle build starts a daemon and compiler workers. On 2026-12-08 about ten parallel builds ran it out of memory. `bin/build-slot <cmd>` runs a command in one of two machine-wide slots (`SKEPTIC_BUILD_SLOTS`, default 2, slots under `/tmp/skeptic-build-slots`) and waits for a free one. Wrap every `./gradlew`, `yarn` test or build, and `bin/check` run in it. A slot is an exclusive `flock` held by a small Perl parent while the command runs: the kernel releases it when the holder exits for any reason, so a slot can neither leak nor be taken twice.
