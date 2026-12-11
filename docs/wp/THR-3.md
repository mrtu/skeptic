---
id: THR-3
milestone: THR
depends: []
module: mcp
owns:
  - "modules/mcp/**"
  - "modules/ai/**"
  - "fixtures/mcp/**"
  - "fixtures/ai/**"
sec: true
status: ready
---

**Goal:** what an agent's turn on a finding runs with (`docs/design/finding-threads.md` §2): the ask MCP tool set behind a token scoped to one finding, and in `ai` the ask's run directory, invocation, settings and start-up assertions, narrower than a review's (no clone, no Bash, no skill, read-only `work/`). This is the sandbox and tool surface of a run over untrusted PR text, so it is security-sensitive. Starts after the coordinator's THR contract commit, in parallel with THR-1.

**Read:** `docs/design/finding-threads.md` (§2, §6, §7), DESIGN §7.2-7.6, §8, §14, IMPLEMENTATION §2-5 and §8, `modules/mcp/README.md` (auth, registry, output budget, submission tools, scoping notes), `modules/ai/README.md` (`rundir`, `runner`, `stream` start-up assertions, `canary`), `contracts/mcp-tools.json` (the ask tools), `contracts/claude-settings.schema.json`, `spikes/s4/REPORT.md`, `CLAUDE.md`.

**Consumes (do not edit):** `core` (`AskScope`, `AskSink`, `InMemoryAskSink`, `ProposalKind`, `ReviewScope`, git ports), `contracts/mcp-tools.json`, `contracts/claude-settings.schema.json`, `fixtures/fake-claude` (the `ask-*` scenarios and `mcp_calls` from the contract commit), `fixtures/stream-json`.

**Deliver:**

- **`mcp.auth`:** a token resolves to a `ReviewScope` or an `AskScope`, never both. Issuing, expiry, revocation and hashing as today.
- **`mcp.ask`:** `AskTools.createRegistry(scope, sink, git, diffs, mapper, intel, facts, outputBudgetBytes)` with the read and navigation tools a review has (minus `plan`, `unit`, `overlay`, `submit_*`, `overlay_*`) plus `thread_reply` and the six `propose_*` tools. Arguments name no PR, commit or finding. `propose_evidence` and `propose_anchor` check anchors exactly as `submit_finding` does (commit and side from the scope, quoted text, binary and 2 MiB refusals, the diff cache). A sink refusal is a successful call with `status: "rejected"` and the fix-it text. Every untrusted string in a message is JSON-quoted.
- **`ai.rundir`:** `RunDirectories.askBuilder(...)` building §2.2's layout: `control/` (settings, `mcp.json` with the ask token, `addendum.md`), an empty `config/`, `work/context/{finding,code,thread,review}.md` written from an `AskSpec` the caller fills, no `repo/`, no shims, no replay. Settings from the review template with `work/` read-only (`denyWrite` on it too), validated against the schema. The addendum: mode, environment (no network, no shell, code through the MCP tools), the tool list from the contract, the data rule word for word from §2.4 point 3, every quoted block in a fence longer than any backtick run in it, the bounds, the writing style section.
- **`ai.runner`:** an ask invocation (`Invocations.ask`): `--tools Read,Grep,Glob`, `--allowedTools` scoped to `//<run>/work/**` and `mcp__skeptic`, `--add-dir <run>/work` only, cwd `<run>/work`, `--effort` and `--model` from the spec, `--max-budget-usd`, the fixed prompt of §2.2. Goldens beside the review's.
- **`ai.stream` start-up assertions per kind:** `StartupAssertions.Expected.ask(...)`: built-in tools exactly `Read`, `Grep`, `Glob`, MCP tools exactly the ask set, no skill required, no expansion check, model and permission mode. The canary listener runs as for a review.
- README sections in both modules.

**Acceptance:**

- `TokenScopingTest` extended: an ask token cannot call `submit_finding` or any `overlay_*`, a review token cannot call `thread_reply` or `propose_*`, and no ask tool accepts a finding, PR or commit argument (schema test over the contract).
- Each `propose_*` happy path and each refusal against `InMemoryAskSink`, anchors outside the scope's commits refused, a binary file refused, a sixth proposal refused with the sink's text.
- `thread_reply` over 4,000 code points is a schema error, a hostile reply (HTML, bidi override, `@team`) is stored as given and returned quoted.
- Golden tests of every generated ask file. Invalid ask settings stop the launch. Every path absolute. `work/` is in `denyWrite` and in no `Edit` allow.
- Against fake-claude: `ask-reply` passes the ask assertions, a scenario whose `system/init` lists `Bash` or `Edit` aborts with the tool assertion's code, a missing MCP server aborts `MCP_NOT_CONNECTED`, `ask-propose` with `mcp_calls` reaches a test MCP endpoint with the bearer token from `mcp.json`.
- The review's goldens and assertions are unchanged.

**Out of scope:** the job handler and cost (THR-4), the HTTP transport and routing (THR-5).

**Checks:** `bin/build-slot env CI=true ./gradlew :mcp:check :ai:check`, `bin/build-slot bin/check`, `bin/check-ownership THR-3`.

**Report:** what was built, deviations, contract change requests, follow-ups. A security review follows before merge.
