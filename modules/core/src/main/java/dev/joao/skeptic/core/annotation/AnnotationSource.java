package dev.joao.skeptic.core.annotation;

/** Who or what made an annotation (§3.1). */
public enum AnnotationSource {
    /** A Claude run: a review, an ask or an explain run. */
    AGENT,
    /** The user, in Skeptic. */
    USER,
    /** A GitHub review thread, synced read-only. */
    GITHUB,
    /** The repository overlay. */
    OVERLAY,
    /** The Java index. */
    INDEX,
    /** Skeptic's own analysis: the plan's signals and stories. */
    ANALYSIS
}
