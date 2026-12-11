package dev.joao.skeptic.findings.internal.annotation;

import dev.joao.skeptic.core.annotation.ResolvedRef;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.anchors.LostBecause;
import dev.joao.skeptic.findings.anchors.RemappedAnchor;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Anchors with a quoted-text hash resolved against a head ({@code docs/design/code-refs-and-annotations.md} §2.6): an
 * anchor at the target commit already is {@code CURRENT}, any other is carried by {@link AnchorService#remapAll}, the
 * existing path, so its text must still match. {@code inDiff} is left false: the app knows the PR's files and sets it.
 */
public final class AnchorRefs {

    private AnchorRefs() {}

    /** The commit an anchor of this side sits at for {@code to}. */
    public static CommitSha target(Side side, Heads to) {
        return side == Side.HEAD ? to.head() : to.mergeBase();
    }

    /**
     * Each anchor resolved against {@code to}, in the same order and under the same keys. Every anchor must hold a ref
     * ({@link Anchor#ref()}). One {@code remapAll} carries every anchor that is not at its target already.
     */
    public static <K> Map<K, List<ResolvedRef>> resolve(Map<K, List<Anchor>> anchors, Heads to, AnchorService service) {
        Map<K, List<Anchor>> carried = new LinkedHashMap<>();
        anchors.forEach((key, list) -> {
            List<Anchor> away = list.stream()
                    .filter(a -> !a.commit().equals(target(a.side(), to)))
                    .toList();
            if (!away.isEmpty()) {
                carried.put(key, away);
            }
        });
        Map<K, List<RemappedAnchor>> remapped = carried.isEmpty() ? Map.of() : service.remapAll(carried, to);
        Map<K, List<ResolvedRef>> resolved = new LinkedHashMap<>();
        anchors.forEach((key, list) -> {
            Iterator<RemappedAnchor> next =
                    remapped.getOrDefault(key, List.of()).iterator();
            List<ResolvedRef> refs = new ArrayList<>(list.size());
            for (Anchor anchor : list) {
                CommitSha target = target(anchor.side(), to);
                if (anchor.commit().equals(target)) {
                    refs.add(ResolvedRef.placed(ResolvedRef.State.CURRENT, ref(anchor), false));
                } else if (next.hasNext()) {
                    refs.add(of(next.next(), target));
                } else {
                    refs.add(ResolvedRef.unplaced(
                            ResolvedRef.State.LOST, "Git could not carry the lines to " + target.shortHex()));
                }
            }
            resolved.put(key, refs);
        });
        return resolved;
    }

    /** What the service made of one anchor, as a resolved ref at {@code target}. */
    static ResolvedRef of(RemappedAnchor remapped, CommitSha target) {
        if (remapped.status() == AnchorStatus.LOST) {
            boolean unmappable = remapped.lostBecause()
                    .filter(LostBecause.UNMAPPABLE::equals)
                    .isPresent();
            return ResolvedRef.unplaced(
                    ResolvedRef.State.LOST,
                    unmappable
                            ? "Git could not carry the lines to " + target.shortHex()
                            : "The lines changed or are gone at " + target.shortHex());
        }
        Optional<CodeRef> at = remapped.after().flatMap(after -> after.anchor().ref());
        if (at.isEmpty()) {
            return ResolvedRef.unplaced(ResolvedRef.State.LOST, "The carried lines cannot be shown as a code ref");
        }
        return ResolvedRef.placed(
                remapped.status() == AnchorStatus.MAPPED ? ResolvedRef.State.UNCHANGED : ResolvedRef.State.MOVED,
                at.get(),
                false);
    }

    private static CodeRef ref(Anchor anchor) {
        return anchor.ref().orElseThrow(() -> new IllegalArgumentException("an anchor a ref cannot hold"));
    }
}
