package dev.joao.skeptic.core.annotation;

import dev.joao.skeptic.core.model.Checks;
import java.util.List;
import java.util.Optional;

/**
 * An item on code, of a registered kind (§3.1). Its targets locate it, the first being the primary one, and its
 * owner opens the kind's own panel for actions.
 *
 * <p>The constructor holds the registry's rules ({@link AnnotationKinds}): the data is the kind's, the source is one
 * the kind allows, every target's anchoring is one the kind allows, and there are no more targets than the kind has.
 *
 * @param id {@code <kind>:<native id>[:<n>]}, stable across requests, at most {@value #ID_MAX} printable ASCII
 *     characters without spaces
 * @param title untrusted text, 1 to {@value #TITLE_MAX} code points. Shown as text only
 * @param excerpt untrusted text, at most {@value #EXCERPT_MAX} code points, never a full body. Shown as text or
 *     sanitised Markdown only
 */
public record Annotation(
        String id,
        AnnotationKind kind,
        AnnotationSource source,
        List<AnnotationTarget> targets,
        String title,
        Optional<String> excerpt,
        AnnotationStatus status,
        AnnotationData data,
        AnnotationProvenance provenance,
        AnnotationOwner owner) {

    /** The most targets of any annotation. */
    public static final int TARGETS_MAX = 20;

    /** The most code points of a title. */
    public static final int TITLE_MAX = 200;

    /** The most code points of an excerpt. */
    public static final int EXCERPT_MAX = 500;

    /** The most characters of an id. */
    public static final int ID_MAX = 512;

    public Annotation {
        Checks.require(
                id.length() <= ID_MAX
                        && id.matches("[!-~]+")
                        && id.startsWith(kind.key() + ":")
                        && id.length() > kind.key().length() + 1,
                "an id is `" + kind.key() + ":<native id>`, printable ASCII without spaces: " + id);
        Checks.require(data.kind() == kind, "data of " + data.kind().key() + " on a " + kind.key());
        AnnotationKinds.Spec spec = AnnotationKinds.spec(kind);
        Checks.require(spec.sources().contains(source), kind.key() + " does not come from " + source);
        Checks.require(!targets.isEmpty(), "an annotation has a target");
        Checks.require(
                targets.size() <= spec.maxTargets(),
                "a " + kind.key() + " has at most " + spec.maxTargets() + " targets");
        for (AnnotationTarget t : targets) {
            Checks.require(
                    spec.anchorings().contains(t.ref().anchoring()),
                    "a " + kind.key() + " is not anchored on " + t.ref().anchoring());
        }
        targets = List.copyOf(targets);
        Checks.require(
                !title.isBlank() && title.codePointCount(0, title.length()) <= TITLE_MAX,
                "a title is 1 to " + TITLE_MAX + " code points");
        excerpt.ifPresent(e -> Checks.require(
                e.codePointCount(0, e.length()) <= EXCERPT_MAX,
                "an excerpt is at most " + EXCERPT_MAX + " code points"));
    }

    /** The first target. */
    public AnnotationTarget primary() {
        return targets.getFirst();
    }

    /** The same annotation with its targets resolved, in the same order. */
    public Annotation withTargets(List<AnnotationTarget> resolved) {
        Checks.require(resolved.size() == targets.size(), "one resolved target per target");
        for (int i = 0; i < resolved.size(); i++) {
            Checks.require(
                    resolved.get(i).ref().equals(targets.get(i).ref())
                            && resolved.get(i).role() == targets.get(i).role(),
                    "resolving keeps each target's ref and role");
        }
        return new Annotation(id, kind, source, resolved, title, excerpt, status, data, provenance, owner);
    }

    /**
     * {@code text} cut to at most {@code max} code points, its last an ellipsis when it was longer, and never empty: for
     * titles and excerpts built from longer untrusted text. Cleaning control and bidi characters is the caller's
     * ({@code UntrustedText} in workflows).
     */
    public static String cut(String text, int max) {
        Checks.require(max >= 1, "max must be positive");
        String t = text.isBlank() ? "(untitled)" : text;
        if (t.codePointCount(0, t.length()) <= max) {
            return t;
        }
        return t.substring(0, t.offsetByCodePoints(0, max - 1)) + "…";
    }
}
