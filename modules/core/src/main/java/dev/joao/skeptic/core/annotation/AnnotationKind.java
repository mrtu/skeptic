package dev.joao.skeptic.core.annotation;

import java.util.Arrays;
import java.util.Optional;

/**
 * The kinds of annotation (§3.2). {@link #key()} is the wire name, the {@code kind} of an {@code Annotation} in the
 * API and the first part of its id. {@link AnnotationKinds} holds each kind's metadata.
 */
public enum AnnotationKind {
    FINDING("finding"),
    HINT("hint"),
    GITHUB_THREAD("github-thread"),
    GRAPH_NOTE("graph-note"),
    FLOW_STEP("flow-step"),
    IMPACTED_POINT("impacted-point"),
    STORY_NODE("story-node"),
    STAGE_NOTE("stage-note"),
    SIGNAL("signal"),
    OVERLAY_NOTE("overlay-note"),
    OVERLAY_FLAG("overlay-flag"),
    PROPOSAL_EVIDENCE("proposal-evidence");

    private final String key;

    AnnotationKind(String key) {
        this.key = key;
    }

    /** The wire name, lower case with dashes. */
    public String key() {
        return key;
    }

    /** The kind with this wire name. */
    public static Optional<AnnotationKind> ofKey(String key) {
        return Arrays.stream(values()).filter(k -> k.key.equals(key)).findFirst();
    }
}
