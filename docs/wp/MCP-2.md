---
id: MCP-2
milestone: M1
depends: [FND-3, MCP-1]
module: mcp
owns:
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/submit/**"
  - "modules/mcp/src/*/java/dev/joao/skeptic/mcp/internal/submit/**"
  - "modules/mcp/src/test/resources/submit/**"
sec: false
status: ready
---

**Goal:** the submission and proposal tools of DESIGN §8.2, registered into MCP-1's `ToolRegistry`, validating what the agent sends and storing it only through `SubmissionSink` and `ProposalSink`.

**Read:** DESIGN §4 (finding model), §7.5, §8, §8.2, §10, IMPLEMENTATION §2-5 and §8, `modules/mcp/README.md`, `contracts/mcp-tools.json` (the `submit_*` and `overlay_*` entries and their `validation` blocks), `CLAUDE.md`.

**Consumes (do not edit):** `mcp.read` (`ToolRegistry`, `ToolResult`, `ToolHandler`, and how `ReadTools.createRegistry` registers tools: add a `SubmitTools.register(registry, ...)` in your package), `core.finding` (`SubmissionSink`, `FindingSubmission`, `DispositionSubmission`, `HintSubmission`, `ReviewScope`, `FindingFileId`), `core.overlay` (`ProposalSink`, `OverlayProposal`), `core.git` (`GitObjects`, `DiffSource`), `contracts/mcp-tools.json`. The registry already enforces the JSON Schema and the `validation` blocks: do not duplicate those checks, test that they hold for your tools.

**Fakes:** `InMemoryFindings` or the `SubmissionSinkContract` fake, `InMemoryProposals`, `InMemoryGit`.

**Deliver:**

- `submit_finding`: ID format, anchors exist at their commit and side with matching quoted text, the primary anchor inside the diff unless `introduced=pre-existing`, flow nodes resolve. Every error is a fix-it message the agent can act on ("anchor 2: line 40 of src/Foo.java at HEAD reads `...`, not `...`").
- `submit_disposition`: ID exists in the scope's `previousIds`, disposition is one of the five.
- `submit_hint`: kind, optional anchor resolved as above, text up to 1,000 characters.
- `overlay_finding`, `overlay_learn`, `overlay_flow`, `overlay_flag`: validated and stored as proposals. The result says queued or rejected with the reason. Not advertised until M4: registration takes a flag, off by default.
- Handlers call only the two sinks and read-only git ports. No tool can enqueue, export, promote or apply.

**Acceptance:**

- One test per validation rule in §8.2, each asserting the fix-it message.
- Tests that a handler stores only through the sinks (a sink spy sees every accepted call, nothing else is touched).
- Schema conformance for your tools as in MCP-1's `SchemaConformanceTest`: registered input schemas equal the contract, outputs validate.
- Untrusted text (titles, rationales, hint text) is stored as given and returned only as JSON values.

**Out of scope:** the HTTP transport (APP-5), merging submissions into the review file (WF-2, FIN-1), overlay application (M4).

**Checks:** `CI=true ./gradlew :mcp:check`, `bin/check`, `bin/check-ownership MCP-2`.

**Report:** what was built, deviations, contract change requests, follow-ups.
