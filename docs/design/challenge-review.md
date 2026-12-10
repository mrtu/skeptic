# Challenge a review (L3)

Design note for the user's request: challenge a review with another agent, then run a re-review that combines the evidence of both. Decision so far (user, 2026-12-10): challengers are Claude models only for now, and the design must allow other vendors later. Status: proposal.

## 1. What a challenge is for

A single review run has two failure modes: false findings (a misread, a claim with no evidence) and missed findings. A challenge attacks both with a second, independent opinion, and the merge keeps only what survives evidence. DESIGN already has the vocabulary: `Finding.verdict` (`CONFIRMED`, `REJECTED`, `UNCERTAIN`) with `verdictReason`, the `VERIFY` job type, and the plan carrying "REJECTED verifier verdicts so the agent doesn't re-argue them" (§6.6). The verifier is Phase 5. L3 is that verifier, made user-triggered and broadened to missed findings.

## 2. Options

**A. Blind second review.** Run a second review with another model, not shown the first, then match findings by anchor overlap and title similarity. Independent, so it finds what the first missed, but matching is fuzzy, it costs a full review, and disagreements come with no argument.

**B. Adversarial challenge.** The challenger sees the first review's findings and must, for each, either confirm it with evidence (a code location, a caller, a test) or reject it with evidence, and may submit findings the first run missed. Cheaper (it checks, it does not re-derive), and every verdict has a reason. Its risk is anchoring: it reads the first review's framing.

**C. Both:** a blind pass for missed findings, then an adversarial pass for verdicts. Most thorough, roughly twice the cost of B.

**Recommendation: B now, C as an option later.** B fits the existing verdict fields, gives the user evidence rather than a second list to reconcile, and its missed-findings channel recovers most of A's benefit. To limit anchoring, the challenger first reads the plan and the diff, writes its own short list of concerns (submitted as hints), and only then receives the findings to judge (two phases in one run, enforced by the tool order: `findings_to_challenge` refuses until at least one `submit_hint` or an explicit "no concerns").

## 3. Flow

1. **Start.** "Challenge this review" on the PR page (enabled when the review is current), with a model and effort picker (default: a different model from the review's, at high effort) and an estimated cost. A `CHALLENGE` job (or `VERIFY` with params, see Q1).
2. **Run.** Same sandbox, replay and MCP set-up as a review (DESIGN §7.2-7.6), but **no skill and no review file**: the challenger never writes `pr-analysis`. Its prompt is Skeptic's own challenge prompt. It submits through MCP only:
   - `submit_verdict(findingId, verdict, reason, evidence anchors)` for every finding of the current review,
   - `submit_finding` for missed findings, stored as drafts with origin "challenger",
   - `submit_hint` for concerns.
3. **Show.** Each finding gets a verdict chip (Confirmed, Rejected, Uncertain) with the challenger's model and reason, the Skeptic mark plus a "challenger" label, and its evidence anchors as links into the diff. Missed findings appear as drafts. Disagreements sort first.
4. **Decide.** The user accepts or overrides each verdict (a pending edit, as today: void a rejected finding, accept a missed one), or goes straight to step 5.
5. **Merge (re-review with evidence).** A normal `REVIEW` job on the same head, whose plan (or, before WF-5, addendum) carries the challenge: each finding's verdict and reason, the missed findings, and the user's decisions. The skill then writes the re-review, dispositioning every ID as usual (a rejected finding becomes Not relevant or Voided with the challenger's reason, a missed finding is added). The file stays the skill's output and passes the linter. Skeptic never edits findings in the file itself.

## 4. Vendor-neutral design

- **Reviewer spec:** `{vendor, model, effort, runner}` in the job params, with `vendor: "anthropic"` the only accepted value now. Cost estimates and price tables keyed by (vendor, model).
- **Runner port:** the `ai` module's runner sits behind a `AgentRunner` interface (start, stream events, result, cost). The Claude CLI runner is the only implementation. Another vendor's agent would need its own runner with the same guarantees: no network beyond the MCP endpoint, a sandbox, replayed `gh`, and the canary. Without those, no other vendor runs (DESIGN §14 holds for every runner).
- **MCP as the interface:** the challenger's whole contract is the MCP tools (`findings_to_challenge`, `submit_verdict`, `submit_finding`, `submit_hint`, plus the read tools). Any agent that speaks MCP can be plugged in later without a new Skeptic surface.
- **Trace:** stored as the runner's raw stream plus Skeptic's normalised `TraceStep` events (UX-4), so the live view works for any runner that maps to them.

## 5. Where it lands

Phase 5 (verifier), after M4. Packages, sizes rough:

- **MCP:** `findings_to_challenge` and `submit_verdict` tools, token scoped to the job, in `contracts/mcp-tools.json`. Size S.
- **AI and workflows:** the `CHALLENGE` job (run directory without the skill, challenge prompt in the addendum, verdict store in `findings`), reviewer spec, cost estimate. Size M, security-sensitive.
- **Plan:** verdicts and missed findings in `plan()` for the merging review (ANA-2's empty verifier list becomes real). Size S.
- **UI:** the challenge dialog, verdict chips, sorting, accept and override, "Merge into a re-review". Size M, after UX-9.

Nothing in the UX round blocks this. UX-4's `TraceStep` and UX-2's addendum sections are the pieces it reuses.

## 6. Open questions for the user

- **Q1.** A new `CHALLENGE` job type, or the existing `VERIFY` type with a `mode` param? Recommendation: reuse `VERIFY`, as DESIGN reserved it for this.
- **Q2.** Default challenger: a different model at the same effort (for example Sonnet challenging an Opus review), or the same model at a higher effort? Cost and independence differ.
- **Q3.** Should the merge step always be a full re-review (cost of a review), or may the user apply verdicts directly as a `human pass` export when no missed findings were accepted (no AI cost)?
- **Q4.** Is the anchoring guard (concerns before seeing findings) worth the extra turns, or do you prefer the plain adversarial pass?
- **Q5.** Budget: a per-challenge cap, or the PR's existing cost cap?
