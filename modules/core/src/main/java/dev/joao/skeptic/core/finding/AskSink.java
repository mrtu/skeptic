package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.job.JobId;

/**
 * Validates and stores what the agent does on a finding during an {@code ASK} job (THR §2.3): its reply to the user's
 * message and its proposals, which change nothing until the user accepts them. Validation failures are returned as
 * {@link AskResult.Rejected}, not thrown, so the MCP tool can hand the agent a fix-it message.
 *
 * <p>Rules every implementation keeps ({@code AskSinkContract}):
 *
 * <ul>
 *   <li>A reply is not blank and at most {@link #MAX_REPLY} code points. A job has one reply: a second replaces the
 *       first until the job is sealed.
 *   <li>A proposal has a rationale, not blank and at most {@link #MAX_RATIONALE} code points, and meets every rule a
 *       user's edit of that kind meets (one-line fields within {@link #MAX_TITLE} and {@link #MAX_FIELD}, no field
 *       markers, no ids of other PRs). A job makes at most {@link #MAX_PROPOSALS_PER_JOB} proposals and one of each
 *       {@link ProposalKind}. A rejected proposal is not counted.
 *   <li>Evidence anchors are {@code RELATED}, one to {@link #MAX_EVIDENCE_ANCHORS} of them, and a new anchor is
 *       {@code PRIMARY}.
 *   <li>{@code REOPEN} only for a closed finding, {@code VOID} only for an open one.
 *   <li>After {@link #seal}, the job's replies and proposals are refused.
 * </ul>
 *
 * <p>Everything is stored for the scope's finding only: no argument names another finding, PR or commit. Text is
 * stored as given apart from control characters (line breaks kept in a reply), and is untrusted wherever it is shown.
 *
 * <p>Implementation: {@code findings} (THR-2). Fake: {@code InMemoryAskSink}. Contract: {@code AskSinkContract}.
 */
public interface AskSink {
    /** The most code points of a reply. */
    int MAX_REPLY = 4_000;

    /** The most code points of a proposal's rationale. */
    int MAX_RATIONALE = 1_000;

    /** The most proposals one job may make. */
    int MAX_PROPOSALS_PER_JOB = 5;

    /** The most code points of a proposed title. */
    int MAX_TITLE = 200;

    /** The most code points of another proposed field: {@code Where}, {@code What}, {@code Failure} or {@code Rule}. */
    int MAX_FIELD = 2_000;

    /** The most code points of a proposed void's reason. */
    int MAX_VOID_REASON = 1_000;

    /** The most anchors of one evidence proposal. */
    int MAX_EVIDENCE_ANCHORS = 10;

    /** Stores the agent's reply to the scope's user message, replacing the job's earlier reply. */
    AskResult reply(AskScope scope, String text);

    /** Stores a proposal for the scope's finding in the {@code PROPOSED} state, or says why not. */
    AskResult propose(AskScope scope, ProposalSubmission proposal);

    /**
     * Ends the job's turn: its reply becomes final and its proposals are attached to it. Called once the job ends,
     * however it ends. Sealing again answers the same, and a job that did nothing seals empty.
     */
    SealedAsk seal(JobId job);
}
