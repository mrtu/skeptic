package dev.joao.skeptic.core.annotation;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.Set;

/**
 * What the annotation endpoint asks each provider for (§3.4).
 *
 * @param head the requested head, a synced head of the PR
 * @param mergeBase the merge-base of that head, the commit of BASE refs
 * @param kinds the kinds wanted, every kind when empty
 * @param sources the sources wanted, every source when empty
 * @param paths the files wanted, every file when empty. A provider keeps an annotation with a target on one of them
 *     and may keep one whose targets have no path (a symbol-only ref): the app filters those once they are resolved
 */
public record AnnotationQuery(
        PrNumber pr,
        CommitSha head,
        CommitSha mergeBase,
        Set<AnnotationKind> kinds,
        Set<AnnotationSource> sources,
        Set<RepoPath> paths) {

    public AnnotationQuery {
        kinds = Set.copyOf(kinds);
        sources = Set.copyOf(sources);
        paths = Set.copyOf(paths);
    }

    /** Everything at a head. */
    public static AnnotationQuery all(PrNumber pr, CommitSha head, CommitSha mergeBase) {
        return new AnnotationQuery(pr, head, mergeBase, Set.of(), Set.of(), Set.of());
    }

    public AnnotationQuery withKinds(Set<AnnotationKind> wanted) {
        return new AnnotationQuery(pr, head, mergeBase, wanted, sources, paths);
    }

    public AnnotationQuery withSources(Set<AnnotationSource> wanted) {
        return new AnnotationQuery(pr, head, mergeBase, kinds, wanted, paths);
    }

    public AnnotationQuery withPaths(Set<RepoPath> wanted) {
        return new AnnotationQuery(pr, head, mergeBase, kinds, sources, wanted);
    }

    /** Whether the query's kind and source filters keep an annotation of this kind and source. */
    public boolean wants(AnnotationKind kind, AnnotationSource source) {
        return (kinds.isEmpty() || kinds.contains(kind)) && (sources.isEmpty() || sources.contains(source));
    }

    /**
     * Whether the path filter keeps an annotation: no filter, a target on a wanted path, or a target without a path, which
     * only resolution can place.
     */
    public boolean wantsPathsOf(Annotation a) {
        return paths.isEmpty()
                || a.targets().stream()
                        .anyMatch(t -> t.ref().path().map(paths::contains).orElse(true));
    }

    /** Whether the query keeps an annotation. */
    public boolean wants(Annotation a) {
        return wants(a.kind(), a.source()) && wantsPathsOf(a);
    }
}
