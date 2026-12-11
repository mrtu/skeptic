package dev.joao.skeptic.core.finding;

import dev.joao.skeptic.core.model.Severity;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Input of a {@code propose_*} tool (THR §2.3): one change to the scope's finding and the agent's rationale. Values are
 * as the agent sent them: {@link AskSink#propose} validates them and answers a fix-it message, never an exception.
 * Anchors are checked against git by the caller, as for {@code submit_finding}, before they reach the sink.
 */
public sealed interface ProposalSubmission {
    /** The kind, one per tool. */
    ProposalKind kind();

    /** Why the agent proposes it, not blank and at most {@link AskSink#MAX_RATIONALE} code points. */
    String rationale();

    /** The finding fields a text proposal may change. */
    enum Field {
        TITLE,
        WHERE,
        WHAT,
        FAILURE,
        RULE
    }

    /** {@code propose_text}: new values for at least one field, each one line. */
    record Text(Map<Field, String> fields, String rationale) implements ProposalSubmission {
        public Text {
            fields = Map.copyOf(fields);
        }

        @Override
        public ProposalKind kind() {
            return ProposalKind.TEXT;
        }
    }

    /** {@code propose_severity}: a new severity. */
    record SeverityChange(Severity to, String rationale) implements ProposalSubmission {
        @Override
        public ProposalKind kind() {
            return ProposalKind.SEVERITY;
        }
    }

    /**
     * {@code propose_evidence}: one to {@link AskSink#MAX_EVIDENCE_ANCHORS} anchors, each {@code RELATED}, and optional
     * new {@code What} and {@code Failure} lines.
     */
    record Evidence(List<AnchorInput> anchors, Optional<String> what, Optional<String> failure, String rationale)
            implements ProposalSubmission {
        public Evidence {
            anchors = List.copyOf(anchors);
        }

        @Override
        public ProposalKind kind() {
            return ProposalKind.EVIDENCE;
        }
    }

    /** {@code propose_anchor}: a new {@code PRIMARY} anchor and the one-line {@code Where} that names it. */
    record Reanchor(AnchorInput anchor, String where, String rationale) implements ProposalSubmission {
        @Override
        public ProposalKind kind() {
            return ProposalKind.ANCHOR;
        }
    }

    /** {@code propose_void}: void an open finding, with the reason the void would record. */
    record VoidFinding(String reason, String rationale) implements ProposalSubmission {
        @Override
        public ProposalKind kind() {
            return ProposalKind.VOID;
        }
    }

    /** {@code propose_reopen}: reopen a closed finding. */
    record Reopen(String rationale) implements ProposalSubmission {
        @Override
        public ProposalKind kind() {
            return ProposalKind.REOPEN;
        }
    }
}
