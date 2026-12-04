---
id: AI-3
milestone: M1
depends: [S5]
module: ai
owns:
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/stream/**"
  - "modules/ai/src/*/java/dev/joao/skeptic/ai/internal/stream/**"
  - "modules/ai/src/test/resources/stream/**"
  - "fixtures/stream-json/**"
  - "fixtures/fake-claude/**"
  - "spikes/ai3/**"
  - "docs/COSTS.md"
sec: false
status: ready
---

**Goal:** parse `claude --output-format stream-json` into typed events, check the start-up assertions, and write a trace with byte offsets, all built on real event shapes rather than guesses.

**Read:** DESIGN §7.3, §7.6, §15, §16, `fixtures/stream-json/README.md` (what S5 saw and what is still unseen), `spikes/s5/README.md` and its scripts, `spikes/s3/` (the MCP spike server and how S3b connected it), `fixtures/fake-claude/README.md`, `modules/ai/README.md`, IMPLEMENTATION §2-5 and §8, `CLAUDE.md`. `docs/COSTS.md` for the cost log format.

**Consumes (do not edit):** `core` (`Clock`, `ProcessRunner`), the AI stream types in `core` if any (ask before changing them, they are provisional until this WP), `modules/ai` packages owned by AI-1 and AI-2.

**Fakes:** `ScriptedProcessRunner`. Parser tests read fixture files, no process needed.

**Deliver:**

1. **Real traces first.** There are none committed. Capture them with small live `claude -p` runs from `spikes/ai3/` (not `/code-review`, which is blocked on SKL-1). Use the S4 invocation and settings from DESIGN §7.3 in a temporary run directory. Cover: a normal run with a tool call and a text answer, the S3 spike MCP server connected as `skeptic` with one MCP tool call, the MCP server missing, a denied tool (`permission_denials`), the budget exceeded (`--max-budget-usd` tiny), the skill listed in `system/init` with `Skill` in `--tools`, and an error result if one can be triggered cheaply. `haiku` or low effort is fine where the shape does not depend on the model. Record every call in `docs/COSTS.md` with the running total.
2. **Redact** per `fixtures/stream-json/README.md` and commit under `fixtures/stream-json/<scenario>.jsonl`, with the README updated to list each trace, how it was made and what is synthetic.
3. **Correct `fixtures/fake-claude`** so its scenarios emit the real shapes. List every change in the fake's README.
4. **Parser** in `ai.stream`: a streaming reader over bytes that yields typed events (`SystemInit` with tools, skills, `mcp_servers` and their status, assistant and user messages with typed content blocks, `Result` with subtype, cost, usage, turns, denials) and keeps unknown event types and fields as raw JSON instead of failing. Every event carries its byte offset and length in the stream.
5. **Start-up assertions** (DESIGN §7.6) as a pure function over `SystemInit` and settings: skill loaded, `skeptic` connected with the expected tools, no unexpected tools, model and permission mode as requested. Each failure has a reason code.
6. **Trace writer:** append raw lines to a trace file and an index of (offset, length, type) so the UI can seek.

**Acceptance:**

- Every committed trace parses with no unknown required fields, and gives the expected assertion outcome and `Result`, in a parameterised test that reads the scenario list from the README or a manifest, not literals.
- A truncated last line, a non-JSON line and an unknown event type are handled and reported, never thrown.
- `fixtures/fake-claude` scenarios parse with the same parser.
- `grep` over `fixtures/stream-json/` finds no real paths, user names, emails or model prose.

**Out of scope:** launching the real run (AI-4), the canary (AI-4), SKL-1 and S5b.

**Checks:** `CI=true ./gradlew :ai:check`, `fixtures/verify.sh`, `bin/check`, `bin/check-ownership AI-3`.

**Report:** traces captured and cost, the shape differences you corrected in the fake, deviations, contract change requests (for example to `core` stream types), follow-ups.
