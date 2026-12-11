package dev.joao.skeptic.findings.internal.annotation;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.annotation.AnnotationTarget;
import dev.joao.skeptic.core.annotation.ResolvedRef;
import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.Heads;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Annotations before their anchors are resolved: each with the anchors its targets came from, in target order, or no
 * anchors for one whose targets carry no quoted hash (a flow step), which the app resolves by lines and symbols.
 */
public final class Drafts {

    /** An annotation and the anchors of its targets, one per target, or none. */
    public record Draft(Annotation annotation, List<Anchor> anchors) {
        public Draft {
            anchors = List.copyOf(anchors);
            if (!anchors.isEmpty() && anchors.size() != annotation.targets().size()) {
                throw new IllegalArgumentException("one anchor per target, or none");
            }
        }
    }

    private Drafts() {}

    /**
     * The drafts the query keeps, in order, with every anchored target resolved against the query's head in one
     * {@code remapAll}.
     */
    public static List<Annotation> resolve(List<Draft> drafts, AnnotationQuery query, AnchorService anchors) {
        List<Draft> kept =
                drafts.stream().filter(d -> query.wants(d.annotation())).toList();
        Map<Integer, List<Anchor>> toResolve = new LinkedHashMap<>();
        for (int i = 0; i < kept.size(); i++) {
            if (!kept.get(i).anchors().isEmpty()) {
                toResolve.put(i, kept.get(i).anchors());
            }
        }
        Map<Integer, List<ResolvedRef>> resolved =
                AnchorRefs.resolve(toResolve, new Heads(query.head(), query.mergeBase()), anchors);
        List<Annotation> out = new ArrayList<>(kept.size());
        for (int i = 0; i < kept.size(); i++) {
            Annotation a = kept.get(i).annotation();
            List<ResolvedRef> refs = resolved.get(i);
            if (refs == null) {
                out.add(a);
                continue;
            }
            List<AnnotationTarget> targets = new ArrayList<>(refs.size());
            for (int t = 0; t < refs.size(); t++) {
                targets.add(a.targets().get(t).withResolved(refs.get(t)));
            }
            out.add(a.withTargets(targets));
        }
        return out;
    }

    /** The time in a ULID, or the epoch for an id that is not one. */
    public static Instant timeOf(String id) {
        return Ulid.isValid(id) ? Ulid.timestamp(id) : Instant.EPOCH;
    }

    /** The anchors a ref can hold, primary ones first, at most {@code max}. */
    public static List<Anchor> referable(List<Anchor> anchors, int max) {
        List<Anchor> all = new ArrayList<>();
        anchors.stream()
                .filter(a -> a.role() == AnchorRole.PRIMARY && a.ref().isPresent())
                .forEach(all::add);
        anchors.stream()
                .filter(a -> a.role() != AnchorRole.PRIMARY && a.ref().isPresent())
                .forEach(all::add);
        return all.size() > max ? List.copyOf(all.subList(0, max)) : List.copyOf(all);
    }

    /** The commit of the first HEAD anchor, the head the item was made at, if any. */
    public static Optional<CommitSha> headOf(List<Anchor> anchors) {
        return anchors.stream()
                .filter(a -> a.side() == Side.HEAD)
                .map(Anchor::commit)
                .findFirst();
    }
}
