package dev.joao.skeptic.core.annotation;

import java.util.Set;

/**
 * One store's annotations (§3.2, §3.4): findings and their flow steps, hints, the threads snapshot, the plan's signals
 * and stories, the overlay, the explanation's stage notes, graph notes. The app composes every provider into one page
 * and resolves each target against the requested head.
 *
 * <p>Every implementation passes {@code AnnotationProviderContract}:
 *
 * <ul>
 *   <li>It serves only the kinds it declares, each from a source the registry allows (the {@link Annotation}
 *       constructor checks the rest).
 *   <li>The kind and source filters are exact: a filtered answer is the unfiltered one restricted to them, in the same
 *       order.
 *   <li>The path filter drops nothing it should keep, an annotation with a target on a wanted path, and keeps nothing
 *       else but annotations with a symbol-only target ({@link AnnotationQuery#wantsPathsOf}).
 *   <li>Ids are unique and stable: asking twice gives the same annotations.
 *   <li>A read failure is a {@link AnnotationBatch.State#FAILED} batch or an exception, which the app turns into one.
 *   <li>It never writes: the endpoint is read-only.
 * </ul>
 */
public interface AnnotationProvider {

    /** A short stable name for the page's {@code sources} list: {@code findings}, {@code hints}, {@code threads}. */
    String name();

    /** The kinds it may serve. */
    Set<AnnotationKind> kinds();

    /** Its annotations for the query, targets unresolved or resolved. */
    AnnotationBatch annotations(AnnotationQuery query);
}
