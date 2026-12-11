package dev.joao.skeptic.app.api.code;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CrossCutting;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.Hover;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The wire form of the code intelligence answers, as the contract's schemas of the same names have them. Every answer
 * carries the {@link IndexStateJson} of the commit it read, so an empty list from a commit that is not indexed never
 * reads as an empty result.
 */
public final class CodeJson {

    /** At most this many packages are listed in {@link IndexStateJson#unresolvedTypes}. */
    static final int UNRESOLVED_PACKAGES = 10;

    private CodeJson() {}

    /** The index states of the contract's {@code IndexState}. */
    public enum State {
        NOT_INDEXED,
        INDEXING,
        FAILED,
        READY,
        /**
         * The index was too busy to say (only {@code /file}, which git serves whatever the index does, wave M3b
         * review, NX-1). Ask again: it says nothing about whether the commit is indexed.
         */
        UNKNOWN
    }

    /**
     * The contract's {@code IndexState}.
     *
     * @param skippedUnits source files the index could not read at the commit, so their declarations and calls are
     *     missing although it is {@code READY}: a list that is not empty may still be incomplete (F18-3)
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record IndexStateJson(
            String commit,
            State state,
            Optional<Integer> files,
            Optional<Double> resolutionRate,
            Optional<Map<String, Integer>> unresolvedTypes,
            Optional<Integer> skippedUnits) {

        static IndexStateJson of(CommitSha commit, Optional<IndexStatus> status) {
            if (status.isEmpty()) {
                return new IndexStateJson(
                        commit.hex(),
                        State.NOT_INDEXED,
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty());
            }
            IndexStatus s = status.get();
            State state = switch (s.state()) {
                case INDEXING -> State.INDEXING;
                case FAILED -> State.FAILED;
                case READY -> State.READY;
            };
            return new IndexStateJson(
                    commit.hex(),
                    state,
                    Optional.of(Math.max(0, s.files())),
                    Optional.of(Math.clamp(s.resolutionRate(), 0.0, 1.0)),
                    Optional.of(largest(s.unresolvedTypes())),
                    Optional.of(s.skippedUnits()));
        }

        boolean ready() {
            return state == State.READY;
        }

        /** The state of a commit whose index could not be read in time (NX-1). */
        static IndexStateJson unknown(CommitSha commit) {
            return new IndexStateJson(
                    commit.hex(),
                    State.UNKNOWN,
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty());
        }

        /** The packages with the most unresolved call sites, most first, then by name. */
        private static Map<String, Integer> largest(Map<String, Integer> unresolved) {
            Map<String, Integer> top = new LinkedHashMap<>();
            unresolved.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue()
                            .reversed()
                            .thenComparing(Map.Entry.comparingByKey()))
                    .limit(UNRESOLVED_PACKAGES)
                    .forEach(e -> top.put(e.getKey(), e.getValue()));
            return top;
        }
    }

    /** The contract's {@code LineRange}. */
    public record LinesJson(int start, int end) {}

    /** The contract's {@code NamePosition}. */
    public record NamePositionJson(int line, int column, int endColumn) {}

    /** The contract's {@code EntryPoint}. */
    public record EntryPointJson(
            String symbol, String kind, String displayName, boolean crossCutting, Map<String, String> detail) {
        static EntryPointJson of(EntryPointFact fact) {
            return new EntryPointJson(
                    fact.symbol().value(),
                    fact.kind().name(),
                    fact.displayName(),
                    fact.crossCutting(),
                    new TreeMap<>(fact.detail()));
        }
    }

    /** The contract's {@code Symbol}. Javadoc and signature are untrusted text. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record SymbolJson(
            String id,
            String kind,
            String name,
            String signature,
            Optional<String> javadoc,
            String path,
            LinesJson lines,
            NamePositionJson namePosition,
            Optional<String> enclosing,
            List<String> modifiers,
            List<String> annotations,
            Optional<List<OverlayNoteJson>> overlay) {
        /** The symbol without overlay notes, as every answer but definition and hover serves it. */
        public SymbolJson(
                String id,
                String kind,
                String name,
                String signature,
                Optional<String> javadoc,
                String path,
                LinesJson lines,
                NamePositionJson namePosition,
                Optional<String> enclosing,
                List<String> modifiers,
                List<String> annotations) {
            this(
                    id,
                    kind,
                    name,
                    signature,
                    javadoc,
                    path,
                    lines,
                    namePosition,
                    enclosing,
                    modifiers,
                    annotations,
                    Optional.empty());
        }

        /** This symbol with the overlay's notes on it. */
        SymbolJson withOverlay(List<OverlayNoteJson> notes) {
            return new SymbolJson(
                    id,
                    kind,
                    name,
                    signature,
                    javadoc,
                    path,
                    lines,
                    namePosition,
                    enclosing,
                    modifiers,
                    annotations,
                    Optional.of(List.copyOf(notes)));
        }

        static SymbolJson of(SymbolFact fact) {
            return new SymbolJson(
                    fact.id().value(),
                    fact.kind().name(),
                    fact.name(),
                    fact.signature(),
                    fact.javadoc(),
                    fact.location().path().value(),
                    new LinesJson(
                            fact.location().lines().start(),
                            fact.location().lines().end()),
                    new NamePositionJson(
                            fact.namePosition().line(),
                            fact.namePosition().column(),
                            fact.namePosition().endColumn()),
                    fact.enclosing().map(SymbolId::value),
                    fact.modifiers().stream().sorted().toList(),
                    fact.annotations());
        }
    }

    /** The contract's {@code Hover}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record HoverJson(SymbolJson symbol, String signature, Optional<String> javadoc) {
        static HoverJson of(Hover hover) {
            return new HoverJson(SymbolJson.of(hover.symbol()), hover.signature(), hover.javadoc());
        }

        /** This hover with the overlay's notes on its symbol. */
        HoverJson withOverlay(List<OverlayNoteJson> notes) {
            return new HoverJson(symbol.withOverlay(notes), signature, javadoc);
        }
    }

    /**
     * The contract's {@code OverlayNote}: an overlay note on a symbol at the viewed commit. The text is untrusted, and
     * cut to {@link #MAX_TEXT} code points with an ellipsis.
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record OverlayNoteJson(
            String module,
            String kind,
            Optional<String> symbol,
            Optional<String> path,
            String text,
            boolean stale,
            boolean byName) {

        /** The longest note text served on a symbol. */
        public static final int MAX_TEXT = 1_000;

        static OverlayNoteJson of(OverlayNote note) {
            return new OverlayNoteJson(
                    note.module(),
                    note.kind(),
                    note.symbol().map(SymbolId::value),
                    note.path().map(RepoPath::value),
                    cut(note.text().strip()),
                    note.stale(),
                    note.byName());
        }

        private static String cut(String text) {
            if (text.codePointCount(0, text.length()) <= MAX_TEXT) {
                return text;
            }
            return text.substring(0, text.offsetByCodePoints(0, MAX_TEXT)) + "…";
        }
    }

    /** The contract's {@code Reference}. */
    public record ReferenceJson(
            String from,
            String target,
            String kind,
            String path,
            int line,
            int column,
            int endLine,
            int endColumn,
            String confidence) {
        static ReferenceJson of(ReferenceFact fact) {
            return new ReferenceJson(
                    fact.from().value(),
                    fact.target().value(),
                    fact.kind().name(),
                    fact.path().value(),
                    fact.line(),
                    fact.column(),
                    fact.endLine(),
                    fact.endColumn(),
                    fact.confidence().name());
        }
    }

    /** The contract's {@code CallSite}, with its confidence and "via" marks. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record CallSiteJson(
            String caller,
            String callee,
            String path,
            int line,
            String kind,
            String confidence,
            Optional<String> via,
            int depth,
            Optional<EntryPointJson> callerEntryPoint) {
        static CallSiteJson of(CallSite site, Optional<EntryPointFact> callerEntryPoint) {
            return new CallSiteJson(
                    site.caller().value(),
                    site.callee().value(),
                    site.path().value(),
                    site.line(),
                    site.kind().name(),
                    site.confidence().name(),
                    site.via().map(SymbolId::value),
                    site.depth(),
                    callerEntryPoint.map(EntryPointJson::of));
        }
    }

    /** The contract's {@code EntryPath}. */
    public record EntryPathJson(EntryPointJson entryPoint, List<CallSiteJson> steps) {
        static EntryPathJson of(EntryPath path) {
            return new EntryPathJson(
                    EntryPointJson.of(path.entryPoint()),
                    path.steps().stream()
                            .map(s -> CallSiteJson.of(s, Optional.empty()))
                            .toList());
        }
    }

    /** The contract's {@code Edge}. */
    public record EdgeJson(String from, String to, String kind) {
        static final Comparator<Edge> ORDER =
                Comparator.comparing(Edge::from).thenComparing(Edge::to).thenComparing(Edge::kind);

        static EdgeJson of(Edge edge) {
            return new EdgeJson(
                    edge.from().value(), edge.to().value(), edge.kind().name());
        }
    }

    /** The contract's {@code Definition}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record DefinitionJson(IndexStateJson index, Optional<SymbolJson> symbol) {}

    /** The contract's {@code HoverResult}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record HoverResultJson(IndexStateJson index, Optional<HoverJson> hover) {}

    /** The contract's {@code References}. */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record ReferencesJson(
            IndexStateJson index, Optional<String> symbol, List<ReferenceJson> references, boolean truncated) {}

    /**
     * The contract's {@code CallSites}.
     *
     * @param crossCutting present on callers of a cross-cutting symbol (GRF-2)
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record CallSitesJson(
            IndexStateJson index,
            String symbol,
            List<CallSiteJson> sites,
            boolean truncated,
            Optional<Boolean> declared,
            Optional<List<String>> emptyReasons,
            Optional<CrossCuttingJson> crossCutting) {

        /** Sites of a symbol that is not cross-cutting, or callees. */
        CallSitesJson(
                IndexStateJson index,
                String symbol,
                List<CallSiteJson> sites,
                boolean truncated,
                Optional<Boolean> declared,
                Optional<List<String>> emptyReasons) {
            this(index, symbol, sites, truncated, declared, emptyReasons, Optional.empty());
        }
    }

    /**
     * The contract's {@code crossCutting} of {@code CallSites} and {@code EntryPaths}: a symbol that applies to many
     * entry points, counted instead of traced (GRF-2).
     */
    public record CrossCuttingJson(
            String symbol,
            String kind,
            int wraps,
            List<String> wrappedKinds,
            List<EntryPointJson> sample,
            String note) {
        static CrossCuttingJson of(CrossCutting marker) {
            return new CrossCuttingJson(
                    marker.symbol().value(),
                    marker.kind().name(),
                    marker.wraps(),
                    marker.wrappedKinds().stream().map(Enum::name).sorted().toList(),
                    marker.sample().stream().map(EntryPointJson::of).toList(),
                    marker.note());
        }
    }

    /** The contract's {@code Overrides}. */
    public record OverridesJson(IndexStateJson index, String symbol, List<SymbolJson> overrides, boolean truncated) {}

    /**
     * The contract's {@code EntryPaths}.
     *
     * @param entryPointKinds the entry point kinds the index recorded at the commit, absent when it is not ready
     * @param testsFrom {@code ENTRY_POINTS} when the index recorded test entry points, {@code TEST_ANNOTATIONS} when
     *     the {@code TEST} paths come from methods with a test annotation instead (APP4-2)
     * @param coverageNotes what the entry points searched leave out, present when the index recorded only
     *     {@code MAIN} entry points, empty paths or not
     * @param crossCutting present when the symbol is cross-cutting, or the search stopped at one (GRF-2)
     */
    @JsonInclude(JsonInclude.Include.NON_ABSENT)
    public record EntryPathsJson(
            IndexStateJson index,
            String symbol,
            List<EntryPathJson> paths,
            boolean truncated,
            Optional<List<String>> emptyReasons,
            Optional<List<String>> entryPointKinds,
            Optional<String> testsFrom,
            Optional<List<String>> coverageNotes,
            Optional<CrossCuttingJson> crossCutting) {

        /** The answer for a commit whose index is not ready: its state and nothing else. */
        static EntryPathsJson notReady(IndexStateJson index, String symbol) {
            return new EntryPathsJson(
                    index,
                    symbol,
                    List.of(),
                    false,
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty(),
                    Optional.empty());
        }
    }

    /** The contract's {@code GraphDiff}. */
    public record GraphDiffJson(
            IndexStateJson index,
            IndexStateJson baseIndex,
            List<EdgeJson> added,
            List<EdgeJson> removed,
            boolean truncated,
            List<String> notReady) {}
}
