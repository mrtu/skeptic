package dev.joao.skeptic.core.annotation;

import static dev.joao.skeptic.core.annotation.AnnotationKinds.Display.OFF;
import static dev.joao.skeptic.core.annotation.AnnotationKinds.Display.ON;
import static dev.joao.skeptic.core.annotation.AnnotationSource.AGENT;
import static dev.joao.skeptic.core.annotation.AnnotationSource.ANALYSIS;
import static dev.joao.skeptic.core.annotation.AnnotationSource.GITHUB;
import static dev.joao.skeptic.core.annotation.AnnotationSource.OVERLAY;
import static dev.joao.skeptic.core.annotation.AnnotationSource.USER;
import static dev.joao.skeptic.core.model.CodeRef.Anchoring.EDGE;
import static dev.joao.skeptic.core.model.CodeRef.Anchoring.FILE;
import static dev.joao.skeptic.core.model.CodeRef.Anchoring.LINES;
import static dev.joao.skeptic.core.model.CodeRef.Anchoring.SYMBOL;

import dev.joao.skeptic.core.model.Checks;
import dev.joao.skeptic.core.model.CodeRef;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The registry of annotation kinds (§3.2): for each kind, its label, the sources that may make it, the anchorings its
 * targets may have, and where it is shown by default. {@link Annotation} checks every annotation against it, so no
 * provider can serve a kind from a source or on an anchoring the registry does not allow. The frontend keeps its own
 * renderers per kind and a generic one for a kind it does not know.
 *
 * <p>Anchorings follow §3.2's table, with {@link CodeRef.Anchoring#FILE} added for a signal on a whole file (a plan
 * signal may name a path without a line), and {@link CodeRef.Anchoring#EDGE} for an impacted point, which §3.5 maps
 * from a changed story node, itself a symbol or an edge from its parent.
 */
public final class AnnotationKinds {

    /** Where a kind may be drawn. */
    public enum Surface {
        DIFF_ZONE,
        GUTTER,
        TREE_BADGE,
        FLOW_CHIP,
        LIST_ROW,
        TIMELINE
    }

    /** Whether a kind is shown on a surface by default, or only when the filter asks for it. */
    public enum Display {
        ON,
        OFF
    }

    /** How a kind is counted on the file tree. */
    public enum Badge {
        COUNT,
        DOT
    }

    /**
     * One kind's metadata.
     *
     * @param label the kind's name for people, singular
     * @param sources who may make it, never empty
     * @param anchorings what its targets may be anchored on, never empty
     * @param maxTargets the most targets an annotation of the kind has, 1 to {@value Annotation#TARGETS_MAX}
     * @param surfaces where it is shown and whether by default. A surface not listed does not show the kind
     * @param badge how the file tree counts it, when {@link Surface#TREE_BADGE} is listed
     */
    public record Spec(
            AnnotationKind kind,
            String label,
            Set<AnnotationSource> sources,
            Set<CodeRef.Anchoring> anchorings,
            int maxTargets,
            Map<Surface, Display> surfaces,
            Optional<Badge> badge) {
        public Spec {
            Checks.require(!label.isBlank(), "a label");
            Checks.require(!sources.isEmpty(), "a kind has a source");
            Checks.require(!anchorings.isEmpty(), "a kind has an anchoring");
            Checks.require(maxTargets >= 1 && maxTargets <= Annotation.TARGETS_MAX, "1 to 20 targets");
            Checks.require(
                    badge.isPresent() == surfaces.containsKey(Surface.TREE_BADGE),
                    "a badge style exactly when the tree shows the kind");
            sources = Set.copyOf(sources);
            anchorings = Set.copyOf(anchorings);
            surfaces = Map.copyOf(surfaces);
        }

        /** Whether the kind is drawn on {@code surface} without the filter asking for it. */
        public boolean shownByDefault(Surface surface) {
            return surfaces.get(surface) == ON;
        }
    }

    private static final Map<AnnotationKind, Spec> SPECS = new EnumMap<>(AnnotationKind.class);

    static {
        add(
                AnnotationKind.FINDING,
                "Finding",
                EnumSet.of(AGENT, USER),
                EnumSet.of(LINES),
                Annotation.TARGETS_MAX,
                Map.of(
                        Surface.DIFF_ZONE, ON,
                        Surface.GUTTER, ON,
                        Surface.TREE_BADGE, ON,
                        Surface.FLOW_CHIP, ON,
                        Surface.LIST_ROW, ON,
                        Surface.TIMELINE, ON),
                Badge.COUNT);
        add(
                AnnotationKind.HINT,
                "Hint",
                EnumSet.of(AGENT),
                EnumSet.of(LINES),
                1,
                Map.of(
                        Surface.DIFF_ZONE, ON,
                        Surface.GUTTER, ON,
                        Surface.TREE_BADGE, ON,
                        Surface.FLOW_CHIP, ON,
                        Surface.LIST_ROW, ON),
                Badge.DOT);
        add(
                AnnotationKind.GITHUB_THREAD,
                "GitHub thread",
                EnumSet.of(GITHUB),
                EnumSet.of(LINES),
                1,
                Map.of(
                        Surface.DIFF_ZONE, ON,
                        Surface.GUTTER, ON,
                        Surface.TREE_BADGE, ON,
                        Surface.LIST_ROW, ON,
                        Surface.TIMELINE, ON),
                Badge.COUNT);
        add(
                AnnotationKind.GRAPH_NOTE,
                "Graph note",
                EnumSet.of(AGENT, USER),
                EnumSet.of(SYMBOL, EDGE),
                1,
                Map.of(
                        Surface.DIFF_ZONE, ON,
                        Surface.GUTTER, ON,
                        Surface.TREE_BADGE, ON,
                        Surface.FLOW_CHIP, ON,
                        Surface.LIST_ROW, ON,
                        Surface.TIMELINE, ON),
                Badge.DOT);
        add(
                AnnotationKind.FLOW_STEP,
                "Flow step",
                EnumSet.of(AGENT),
                EnumSet.of(LINES, SYMBOL),
                1,
                Map.of(Surface.GUTTER, ON, Surface.FLOW_CHIP, ON),
                null);
        add(
                AnnotationKind.IMPACTED_POINT,
                "Impacted point",
                EnumSet.of(ANALYSIS),
                EnumSet.of(SYMBOL, EDGE),
                1,
                Map.of(Surface.GUTTER, ON, Surface.TREE_BADGE, ON, Surface.FLOW_CHIP, ON, Surface.LIST_ROW, ON),
                Badge.DOT);
        add(
                AnnotationKind.STORY_NODE,
                "Story node",
                EnumSet.of(ANALYSIS, OVERLAY),
                EnumSet.of(SYMBOL, EDGE),
                1,
                Map.of(Surface.FLOW_CHIP, ON, Surface.LIST_ROW, ON),
                null);
        add(
                AnnotationKind.STAGE_NOTE,
                "Stage note",
                EnumSet.of(AGENT),
                EnumSet.of(SYMBOL, EDGE),
                1,
                Map.of(
                        Surface.DIFF_ZONE, OFF,
                        Surface.GUTTER, ON,
                        Surface.FLOW_CHIP, ON,
                        Surface.LIST_ROW, ON,
                        Surface.TIMELINE, ON),
                null);
        add(
                AnnotationKind.SIGNAL,
                "Signal",
                EnumSet.of(ANALYSIS),
                EnumSet.of(FILE, LINES, SYMBOL),
                1,
                Map.of(Surface.GUTTER, OFF, Surface.FLOW_CHIP, OFF, Surface.LIST_ROW, ON),
                null);
        add(
                AnnotationKind.OVERLAY_NOTE,
                "Overlay note",
                EnumSet.of(OVERLAY),
                EnumSet.of(SYMBOL),
                1,
                Map.of(Surface.DIFF_ZONE, OFF, Surface.GUTTER, OFF, Surface.FLOW_CHIP, OFF, Surface.LIST_ROW, ON),
                null);
        add(
                AnnotationKind.OVERLAY_FLAG,
                "Overlay flag",
                EnumSet.of(OVERLAY),
                EnumSet.of(SYMBOL),
                1,
                Map.of(
                        Surface.DIFF_ZONE, ON,
                        Surface.GUTTER, ON,
                        Surface.TREE_BADGE, ON,
                        Surface.FLOW_CHIP, ON,
                        Surface.LIST_ROW, ON),
                Badge.DOT);
        add(
                AnnotationKind.PROPOSAL_EVIDENCE,
                "Proposal evidence",
                EnumSet.of(AGENT),
                EnumSet.of(LINES),
                Annotation.TARGETS_MAX,
                Map.of(Surface.GUTTER, OFF),
                null);
    }

    private AnnotationKinds() {}

    /** A kind's metadata. Every kind has one. */
    public static Spec spec(AnnotationKind kind) {
        Spec spec = SPECS.get(kind);
        if (spec == null) {
            throw new IllegalStateException("no spec for " + kind);
        }
        return spec;
    }

    /** Every kind's metadata, in the order of {@link AnnotationKind}. */
    public static List<Spec> all() {
        return List.copyOf(SPECS.values());
    }

    private static void add(
            AnnotationKind kind,
            String label,
            Set<AnnotationSource> sources,
            Set<CodeRef.Anchoring> anchorings,
            int maxTargets,
            Map<Surface, Display> surfaces,
            @org.jspecify.annotations.Nullable Badge badge) {
        SPECS.put(kind, new Spec(kind, label, sources, anchorings, maxTargets, surfaces, Optional.ofNullable(badge)));
    }
}
