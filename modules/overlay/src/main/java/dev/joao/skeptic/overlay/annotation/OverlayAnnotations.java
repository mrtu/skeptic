package dev.joao.skeptic.overlay.annotation;

import dev.joao.skeptic.core.annotation.Annotation;
import dev.joao.skeptic.core.annotation.AnnotationBatch;
import dev.joao.skeptic.core.annotation.AnnotationData;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.annotation.AnnotationOwner;
import dev.joao.skeptic.core.annotation.AnnotationProvenance;
import dev.joao.skeptic.core.annotation.AnnotationProvider;
import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.annotation.AnnotationSource;
import dev.joao.skeptic.core.annotation.AnnotationStatus;
import dev.joao.skeptic.core.annotation.AnnotationStatus.Tone;
import dev.joao.skeptic.core.annotation.AnnotationTarget;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The overlay's notes and flags on the PR's changed symbols as annotations ({@code
 * docs/design/code-refs-and-annotations.md} §3.5): each a symbol ref at the requested head, the viewed commit, with
 * {@code provenance.commit} the overlay's commit. A {@code flag} note is an {@code overlay-flag}, every other kind
 * ({@code contract}, {@code logic}, {@code finding}) an {@code overlay-note}. A stale note is {@code OVERLAY_CHANGED}.
 * Ids are {@code <kind>:<symbol hash>:<n>}: a symbol id may be long or hold any letter, an id may not.
 *
 * <p>The overlay off is {@link AnnotationBatch.State#OFF} with the reason, and no changed symbols yet (no plan) is
 * {@link AnnotationBatch.State#NOT_RUN}, never an empty list. Read-only.
 */
public final class OverlayAnnotations implements AnnotationProvider {

    /** The provider's name in the page's {@code sources}. */
    public static final String NAME = "overlay";

    /** The most notes served per symbol, as the code API's definition carries. */
    public static final int NOTES_PER_SYMBOL = 20;

    private static final Set<AnnotationKind> KINDS =
            EnumSet.of(AnnotationKind.OVERLAY_NOTE, AnnotationKind.OVERLAY_FLAG);

    /**
     * The symbols whose notes to serve at a head and the time they were listed (the plan's), empty when there is no
     * list yet.
     */
    @FunctionalInterface
    public interface ChangedSymbols {
        Optional<Symbols> of(PrNumber pr, CommitSha head);
    }

    /** The changed symbols and when they were listed. */
    public record Symbols(List<SymbolId> symbols, Instant listedAt) {
        public Symbols {
            symbols = List.copyOf(symbols);
        }
    }

    private final Optional<OverlayQuery> overlay;
    private final String off;
    private final ChangedSymbols symbols;
    private final Supplier<Optional<Instant>> loadedAt;

    private OverlayAnnotations(
            Optional<OverlayQuery> overlay, String off, ChangedSymbols symbols, Supplier<Optional<Instant>> loadedAt) {
        this.overlay = overlay;
        this.off = off;
        this.symbols = symbols;
        this.loadedAt = loadedAt;
    }

    /**
     * Over the overlay reader.
     *
     * @param loadedAt when the overlay was last read, the notes' time. The symbols' listing time without one
     */
    public static OverlayAnnotations of(
            OverlayQuery overlay, ChangedSymbols symbols, Supplier<Optional<Instant>> loadedAt) {
        return new OverlayAnnotations(Optional.of(overlay), "", symbols, loadedAt);
    }

    /** The overlay turned off in the configuration, and why. */
    public static OverlayAnnotations off(String why) {
        return new OverlayAnnotations(
                Optional.empty(),
                why.isBlank() ? "The overlay is off" : why,
                (pr, head) -> Optional.empty(),
                Optional::empty);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<AnnotationKind> kinds() {
        return KINDS;
    }

    /** A token that changes with the overlay's commit and the changed symbols' listing. */
    public String version(PrNumber pr, CommitSha head) {
        if (overlay.isEmpty()) {
            return "off";
        }
        return overlay.get().overlayCommit().map(CommitSha::hex).orElse("none")
                + "@" + loadedAt.get().map(Instant::toString).orElse("")
                + "/"
                + symbols.of(pr, head)
                        .map(s -> s.listedAt() + ":" + s.symbols().hashCode())
                        .orElse("none");
    }

    @Override
    public AnnotationBatch annotations(AnnotationQuery query) {
        if (overlay.isEmpty()) {
            return AnnotationBatch.empty(AnnotationBatch.State.OFF, Annotation.cut(off, AnnotationBatch.DETAIL_MAX));
        }
        if (!query.wants(AnnotationKind.OVERLAY_NOTE, AnnotationSource.OVERLAY)
                && !query.wants(AnnotationKind.OVERLAY_FLAG, AnnotationSource.OVERLAY)) {
            return AnnotationBatch.ok(List.of());
        }
        Optional<Symbols> changed = symbols.of(query.pr(), query.head());
        if (changed.isEmpty()) {
            return AnnotationBatch.empty(
                    AnnotationBatch.State.NOT_RUN, "No changed symbols yet: the overlay's notes follow the plan");
        }
        OverlayQuery reader = overlay.get();
        CommitSha commit = reader.overlayCommit().orElse(query.head());
        Instant at = loadedAt.get().orElse(changed.get().listedAt());
        List<Annotation> all = new ArrayList<>();
        for (SymbolId symbol : changed.get().symbols()) {
            List<OverlayNote> notes = reader.forSymbol(symbol, query.head());
            String hash = hash(symbol);
            for (int i = 0; i < notes.size() && i < NOTES_PER_SYMBOL; i++) {
                note(notes.get(i), symbol, hash + ":" + (i + 1), commit, at, query)
                        .ifPresent(all::add);
            }
        }
        return AnnotationBatch.ok(all.stream().filter(query::wants).toList());
    }

    private static Optional<Annotation> note(
            OverlayNote note, SymbolId symbol, String id, CommitSha commit, Instant at, AnnotationQuery query) {
        boolean flag = note.kind().equals("flag");
        AnnotationKind kind = flag ? AnnotationKind.OVERLAY_FLAG : AnnotationKind.OVERLAY_NOTE;
        try {
            return Optional.of(new Annotation(
                    kind.key() + ":" + id,
                    kind,
                    AnnotationSource.OVERLAY,
                    List.of(AnnotationTarget.of(ref(note, symbol, query.head()), AnnotationTarget.Role.PRIMARY)),
                    Annotation.cut(note.text(), Annotation.TITLE_MAX),
                    note.text().codePointCount(0, note.text().length()) > Annotation.TITLE_MAX
                            ? Optional.of(Annotation.cut(note.text(), Annotation.EXCERPT_MAX))
                            : Optional.empty(),
                    note.stale()
                            ? AnnotationStatus.of("stale", Tone.ATTENTION)
                            : flag
                                    ? AnnotationStatus.of("flagged", Tone.ATTENTION)
                                    : AnnotationStatus.of("current", Tone.NEUTRAL),
                    flag
                            ? new AnnotationData.OverlayFlag(token(note.module()), "flag")
                            : new AnnotationData.OverlayNote(token(note.module()), token(note.kind()), note.byName()),
                    new AnnotationProvenance(
                            Optional.empty(),
                            commit,
                            at,
                            Optional.empty(),
                            note.stale()
                                    ? Optional.of(AnnotationProvenance.OutOfDate.OVERLAY_CHANGED)
                                    : Optional.empty()),
                    AnnotationOwner.of("overlay-note", id)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * The symbol at the viewed commit. A contract or logic note names the file of the entry it was joined through,
     * which is the symbol's file, so the ref carries it. A flag or finding names its evidence's file, which need not
     * be the symbol's, so the ref has none.
     */
    static CodeRef ref(OverlayNote note, SymbolId symbol, CommitSha viewed) {
        boolean entryFile = note.kind().equals("contract") || note.kind().equals("logic");
        return new CodeRef(
                viewed,
                Side.HEAD,
                entryFile ? note.path() : Optional.empty(),
                Optional.empty(),
                Optional.of(symbol),
                Optional.empty());
    }

    /** A module or kind as a token: spaces and other characters outside printable ASCII made {@code _}, at most 100. */
    static String token(String name) {
        StringBuilder out = new StringBuilder();
        name.codePoints()
                .limit(AnnotationData.TOKEN_MAX)
                .forEach(cp -> out.append(cp > ' ' && cp <= '~' ? (char) cp : '_'));
        return out.isEmpty() ? "_" : out.toString();
    }

    /** The first 16 hex digits of the SHA-256 of a symbol id. */
    static String hash(SymbolId symbol) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256").digest(symbol.value().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
