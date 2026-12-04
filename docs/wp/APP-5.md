---
id: APP-5
milestone: M1
depends: [S3, S5, MCP-1]
module: app
owns:
  - "modules/app/src/*/java/dev/joao/skeptic/app/mcp/**"
  - "modules/app/src/main/java/dev/joao/skeptic/app/wiring/McpWiring.java"
  - "modules/app/src/test/resources/mcp/**"
sec: true
status: ready
---

**Goal:** the MCP Streamable HTTP transport at `/mcp`, serving MCP-1's registry to the `claude` process of a running job, behind the per-job bearer token.

**Read:** DESIGN §7.3, §8, §14, IMPLEMENTATION §2-5 and §8, `spikes/s3/REPORT.md` and the S3b spike code under `spikes/s3/` (the transport that works with claude CLI 2.1.322: stateless, no `initialize` required, protocol version in `_meta`), `modules/mcp/README.md`, `modules/app/README.md`, `contracts/mcp-tools.json`, `CLAUDE.md`.

**Consumes (do not edit):** `mcp.read` (`ReadTools`, `ToolRegistry`, `ToolResult`), `mcp.auth` (`TokenIssuer`, `BearerToken`, token to `ReviewScope` resolution), app security filters (APP-1: `/mcp` is exempt from the session token but loopback only. Ask the coordinator if a filter needs changing), the MCP library already in `gradle/libs.versions.toml` (S3 chose it).

**Fakes:** `InMemoryPrSnapshots`, `InMemoryFactsStore`, `InMemoryGit`, `MutableClock`.

**Deliver:**

- Servlet or controller registration at `/mcp` per the S3 result, `tools/list` and `tools/call` mapped onto the registry, results and tool errors in MCP's shape.
- Bearer token check on every request: missing, malformed, unknown, expired or revoked tokens get 401 with no detail about which. The token resolves to the job's `ReviewScope`, and that scope is the only one passed to tools. Token values never appear in logs or error bodies.
- Request size limit and a per-call timeout. A tool exception becomes a tool error, never a stack trace.
- `McpWiring` building the registry from the app's ports, taken as beans by type (`PrSnapshots`, `FactsStore`, `GitObjects`). APP-2 runs in parallel and defines those beans in its own wiring classes: do not define them yourself. Your tests supply fakes as beans.

**Acceptance:**

- Token rejection unit tests for each case above, plus one showing a token for PR A cannot read PR B.
- `tools/list` returns exactly the MCP-1 tools with the contract's schemas.
- A request from a non-loopback address is refused even with a valid token.
- `live` test (tag `live`): `claude -p` with an `--mcp-config` pointing at a test app lists the `skeptic` tools as connected in `system/init`. Record its cost in your report (the coordinator adds it to `docs/COSTS.md`).

**Out of scope:** submission tools (MCP-2 registers them, wiring them in is a one-line follow-up), token issuance at job start (WF-2).

**Checks:** `CI=true ./gradlew :app:check`, `bin/check`, `bin/check-ownership APP-5`.

**Report:** what was built, deviations, contract change requests, follow-ups, live costs.
