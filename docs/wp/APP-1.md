---
id: APP-1
milestone: M1
depends: []
module: app
owns:
  - "modules/app/src/*/java/dev/joao/skeptic/app/config/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/security/**"
  - "modules/app/src/*/java/dev/joao/skeptic/app/wiring/**"
  - "modules/app/src/*/resources/application*.yaml"
  - "modules/app/src/test/resources/**"
  - "modules/app/README.md"
  - "modules/app/build.gradle.kts"
sec: true
status: ready
---

**Goal:** the app's configuration, security headers and module wiring, so later WPs only add a controller or a wiring class.

**Read:** DESIGN §11.4, §12, §13, §14, IMPLEMENTATION §2-5 and §8, `modules/app/README.md`, `modules/store/README.md`, `spikes/s2/REPORT.md` (CSP decision), `CLAUDE.md`. Existing code in `app/security` (`LoopbackOnlyFilter`, `SessionTokenFilter`) and `app/config`.

**Consumes (do not edit):** `contracts/csp.txt` (the one CSP value), `contracts/openapi.yaml` (`X-Skeptic-Session`, `/api/session`), `store` (data source, per-module Flyway runner), `UlidGenerator`, `Clock`.

**Deliver:**

- `SkepticProperties` (`@ConfigurationProperties("skeptic")`) as a record tree: port, data dir, run root, skill dir, corpus dir, netspring clone, cost cap, feature flags, CSP. Validated at start-up, with clear messages for missing paths.
- Security headers on every response: `Content-Security-Policy` from `skeptic.security.content-security-policy`, whose default in `application.yaml` is exactly `contracts/csp.txt`, plus `X-Content-Type-Options`, `Referrer-Policy: no-referrer`, `X-Frame-Options: DENY`, `Cross-Origin-Opener-Policy`.
- Review the existing loopback and session token filters against DESIGN §13-14: per-session token on every state-changing request, `Origin` and `Sec-Fetch-Site` checks on all requests including GET, `/mcp` exempt from the session token (it uses its own bearer token in APP-5) but still loopback only.
- Module migration orchestration: at start-up run each module's Flyway location (`db/<module>`, table `flyway_<module>`) in dependency order (store users: jobs, workflows, findings, overlay, app). Missing locations are skipped, so modules can add migrations later without touching app.
- One `@Configuration` per module under `app/wiring/` for what exists today: `CoreWiring` (system `Clock`, `UlidGenerator`), `StoreWiring`. Leave a short comment in the README on how later WPs add theirs.

**Acceptance:**

- Header tests: every response, including errors and the SPA fallback, carries the CSP from config, and a test asserts the `application.yaml` default equals `contracts/csp.txt` byte for byte (trimmed).
- Requests from a non-loopback address, with a cross-site `Origin`, with `Sec-Fetch-Site: cross-site`, or a POST without the session token are refused. Same-origin requests with the token pass.
- Migration orchestration test with two fake module locations in test resources, run in order, each with its own history table.
- Start-up fails with a readable message for an invalid `skeptic.*` value.

**Out of scope:** REST controllers (APP-2 onwards), MCP transport (APP-5), SSE.

**Checks:** `CI=true ./gradlew :app:check :app:bootJar`, `bin/check`, `bin/check-ownership APP-1`.

**Report:** what was built, deviations from the design, contract change requests, follow-ups.
