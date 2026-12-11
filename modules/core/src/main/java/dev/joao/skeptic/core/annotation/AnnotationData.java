package dev.joao.skeptic.core.annotation;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.model.Checks;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.plan.EdgeProvenance;
import java.util.List;
import java.util.Optional;

/**
 * The small, kind-specific part of an annotation (§3.1), one record per kind. The full body stays on the kind's own
 * endpoint. Names in here (a story id, a module, a signal kind) are tokens: 1 to {@value #TOKEN_MAX} printable ASCII
 * characters without spaces.
 */
public sealed interface AnnotationData {

    /** The most characters of a token. */
    int TOKEN_MAX = 100;

    /** The kind the data belongs to. */
    AnnotationKind kind();

    /** A review finding: its severity and, once exported, its file id. */
    record Finding(Severity severity, Optional<FindingFileId> fileId) implements AnnotationData {
        @Override
        public AnnotationKind kind() {
            return AnnotationKind.FINDING;
        }
    }

    /** A hint the agent left for the user. */
    record Hint(HintKind hint) implements AnnotationData {
        /** The contract's {@code Hint.kind}. */
        public enum HintKind {
            INTENT,
            RISK,
            QUESTION,
            USE_CASE,
            TEST_GAP
        }

        @Override
        public AnnotationKind kind() {
            return AnnotationKind.HINT;
        }
    }

    /** A GitHub review thread. */
    record GithubThread(boolean resolved, boolean outdated, int comments) implements AnnotationData {
        public GithubThread {
            Checks.require(comments >= 1, "a thread has a comment");
        }

        @Override
        public AnnotationKind kind() {
            return AnnotationKind.GITHUB_THREAD;
        }
    }

    /**
     * A note on a method or a call (§4).
     *
     * @param confidence for a note on a call, how sure the index is of the edge
     */
    record GraphNote(NoteType note, Optional<Confidence> confidence) implements AnnotationData {
        /** What a graph note says. */
        public enum NoteType {
            /** When the code runs: "when {@code x} is true". */
            CONDITION,
            /** What stops it: "only reached when the cache misses". */
            GUARD,
            /** What it does that a reader needs to know. */
            EFFECT,
            /** Anything else. */
            NOTE
        }

        @Override
        public AnnotationKind kind() {
            return AnnotationKind.GRAPH_NOTE;
        }
    }

    /**
     * A step of a finding's flow.
     *
     * @param step 1-based, in the flow's order
     */
    record FlowStep(int step, boolean computed) implements AnnotationData {
        public FlowStep {
            Checks.require(step >= 1, "steps are 1-based");
        }

        @Override
        public AnnotationKind kind() {
            return AnnotationKind.FLOW_STEP;
        }
    }

    /**
     * A changed point on a story's path.
     *
     * @param changeKinds as {@code StoryNode.changeKinds}: added, removed, body, signature and so on, at most 10
     */
    record ImpactedPoint(String story, List<String> changeKinds) implements AnnotationData {
        public ImpactedPoint {
            token(story, "story");
            Checks.require(changeKinds.size() <= 10, "at most 10 change kinds");
            changeKinds.forEach(k -> token(k, "change kind"));
            changeKinds = List.copyOf(changeKinds);
        }

        @Override
        public AnnotationKind kind() {
            return AnnotationKind.IMPACTED_POINT;
        }
    }

    /**
     * A node of a story's call tree.
     *
     * @param index the node's index in the story's preorder
     * @param edge how sure the edge from its parent is, absent for a root
     */
    record StoryNode(String story, int index, Optional<EdgeProvenance> edge) implements AnnotationData {
        public StoryNode {
            token(story, "story");
            Checks.require(index >= 0, "node indexes start at 0");
        }

        @Override
        public AnnotationKind kind() {
            return AnnotationKind.STORY_NODE;
        }
    }

    /**
     * An explanation's note on one stage of a story.
     *
     * @param order 1-based reading order within the story
     */
    record StageNote(String story, int order) implements AnnotationData {
        public StageNote {
            token(story, "story");
            Checks.require(order >= 1, "stage order is 1-based");
        }

        @Override
        public AnnotationKind kind() {
            return AnnotationKind.STAGE_NOTE;
        }
    }

    /** A plan signal. */
    record Signal(String signal, double weight) implements AnnotationData {
        public Signal {
            token(signal, "signal");
            Checks.require(Double.isFinite(weight), "a finite weight");
        }

        @Override
        public AnnotationKind kind() {
            return AnnotationKind.SIGNAL;
        }
    }

    /**
     * An overlay note on a symbol.
     *
     * @param byName joined by type and member name only, a guess (FIX-27)
     */
    record OverlayNote(String module, String note, boolean byName) implements AnnotationData {
        public OverlayNote {
            token(module, "module");
            token(note, "note kind");
        }

        @Override
        public AnnotationKind kind() {
            return AnnotationKind.OVERLAY_NOTE;
        }
    }

    /** An overlay flag on a symbol. */
    record OverlayFlag(String module, String flag) implements AnnotationData {
        public OverlayFlag {
            token(module, "module");
            token(flag, "flag");
        }

        @Override
        public AnnotationKind kind() {
            return AnnotationKind.OVERLAY_FLAG;
        }
    }

    /** An anchor a proposal on a finding cites as evidence. */
    record ProposalEvidence(String proposal, String proposalKind) implements AnnotationData {
        public ProposalEvidence {
            token(proposal, "proposal");
            token(proposalKind, "proposal kind");
        }

        @Override
        public AnnotationKind kind() {
            return AnnotationKind.PROPOSAL_EVIDENCE;
        }
    }

    private static void token(String value, String what) {
        Checks.require(
                value.length() <= TOKEN_MAX && value.matches("[!-~]+"),
                "a " + what + " is 1 to " + TOKEN_MAX + " printable ASCII characters without spaces");
    }
}
