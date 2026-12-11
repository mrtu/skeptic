package dev.joao.skeptic.analyse.impact;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.changes.ChangedFile;
import dev.joao.skeptic.analyse.changes.ChangedSymbol;
import dev.joao.skeptic.analyse.changes.FileHunk;
import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.analyse.changes.LayerRules;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.ChangeType;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.core.testing.StubCodeIntel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A PR for impact and plan tests: base and head trees in an {@link InMemoryGit}, changed symbols declared by hand and
 * located by a marker in their file (so their lines and hunks are the real ones), the index's state in an {@link
 * InMemoryCodeFacts}, and canned call-graph answers in a {@link StubCodeIntel}.
 */
public final class PrFixture {
    private static final LayerRules RULES = LayerRules.defaults();

    public final InMemoryGit git;
    public final CommitSha base;
    public final CommitSha head;
    public final InMemoryCodeFacts facts = new InMemoryCodeFacts();
    public final StubCodeIntel intel = new StubCodeIntel();
    private final PrDiff diff;
    private final List<ChangedSymbol> symbols = new ArrayList<>();

    public PrFixture(Map<String, String> baseTree, Map<String, String> headTree) {
        git = InMemoryGit.of(RepoSpec.builder()
                .commit("base", List.of(), baseTree)
                .commit("head", List.of("base"), headTree)
                .build());
        base = git.sha("base");
        head = git.sha("head");
        diff = git.diff(base, head);
    }

    /** Lines joined into a file with a final newline. */
    public static String src(String... lines) {
        return String.join("\n", lines) + "\n";
    }

    /** Marks both sides indexed and ready. */
    public PrFixture ready() {
        facts.at(base);
        facts.at(head);
        return this;
    }

    /** A symbol only at the head, declared on the line holding {@code marker}. */
    public PrFixture added(SymbolKind kind, String id, String path, String marker) {
        symbols.add(symbol(
                kind,
                Optional.empty(),
                Optional.of(SymbolId.of(id)),
                EnumSet.of(ChangeKind.ADDED),
                path,
                Optional.empty(),
                Optional.of(marker)));
        return this;
    }

    /** A symbol only at the merge-base, declared on the line holding {@code marker}. */
    public PrFixture removed(SymbolKind kind, String id, String path, String marker) {
        symbols.add(symbol(
                kind,
                Optional.of(SymbolId.of(id)),
                Optional.empty(),
                EnumSet.of(ChangeKind.REMOVED),
                path,
                Optional.of(marker),
                Optional.empty()));
        return this;
    }

    /** A symbol at both sides with the same id and marker. */
    public PrFixture modified(SymbolKind kind, String id, String path, String marker, ChangeKind... kinds) {
        return modified(kind, id, id, path, marker, marker, kinds);
    }

    /** A symbol at both sides, its id and marker at each. */
    public PrFixture modified(
            SymbolKind kind,
            String baseId,
            String headId,
            String path,
            String baseMarker,
            String headMarker,
            ChangeKind... kinds) {
        symbols.add(symbol(
                kind,
                Optional.of(SymbolId.of(baseId)),
                Optional.of(SymbolId.of(headId)),
                EnumSet.copyOf(List.of(kinds)),
                path,
                Optional.of(baseMarker),
                Optional.of(headMarker)));
        return this;
    }

    public PrDiff diff() {
        return diff;
    }

    public ReviewScope scope() {
        return new ReviewScope(JobId.of("01JDZQ0000000000000000000A"), new PrNumber(7), base, head, Set.of());
    }

    /** The change set: both sides ready when the facts say so, every diff file, the declared symbols in order. */
    public ChangeSet changes() {
        IndexAvailability b = IndexAvailability.of(facts.status(base));
        IndexAvailability h = IndexAvailability.of(facts.status(head));
        boolean ready = b == IndexAvailability.READY && h == IndexAvailability.READY;
        List<ChangedFile> files = new ArrayList<>();
        for (FileDiff f : diff.files()) {
            files.add(new ChangedFile(
                    f.path(),
                    f.change() == ChangeType.ADDED ? Optional.empty() : f.basePath(),
                    f.change(),
                    RULES.layer(f.path()),
                    f.path().isJava(),
                    ready,
                    List.of(RepoPath.of("CLAUDE.md")),
                    RULES.skillReferences(f.path())));
        }
        files.sort(Comparator.comparing(ChangedFile::path));
        List<ChangedSymbol> sorted = new ArrayList<>(symbols);
        sorted.sort(Comparator.comparing((ChangedSymbol s) -> s.location().path())
                .thenComparingInt(s -> s.location().lines().start())
                .thenComparing(ChangedSymbol::id));
        return new ChangeSet(base, head, b, h, files, ready ? sorted : List.of());
    }

    private ChangedSymbol symbol(
            SymbolKind kind,
            Optional<SymbolId> baseId,
            Optional<SymbolId> headId,
            Set<ChangeKind> kinds,
            String path,
            Optional<String> baseMarker,
            Optional<String> headMarker) {
        RepoPath p = RepoPath.of(path);
        Optional<SourceLocation> baseLoc = baseMarker.map(m -> locate(base, p, m));
        Optional<SourceLocation> headLoc = headMarker.map(m -> locate(head, p, m));
        List<FileHunk> hunks = new ArrayList<>();
        for (FileDiff f : diff.files()) {
            if (!f.path().equals(p)) {
                continue;
            }
            for (Hunk h : f.hunks()) {
                boolean touches = false;
                for (DiffLine l : h.lines()) {
                    if (l.kind() == DiffLine.Kind.ADDED
                            && headLoc.isPresent()
                            && headLoc.get().lines().contains(l.headLine().getAsInt())) {
                        touches = true;
                    }
                    if (l.kind() == DiffLine.Kind.REMOVED
                            && baseLoc.isPresent()
                            && baseLoc.get().lines().contains(l.baseLine().getAsInt())) {
                        touches = true;
                    }
                }
                if (touches) {
                    hunks.add(new FileHunk(p, h));
                }
            }
        }
        return new ChangedSymbol(baseId, headId, kind, kinds, baseLoc, headLoc, hunks, RULES.layer(p));
    }

    /**
     * The declaration on the line holding {@code marker}: that line alone when it ends with {@code ;}, else up to the
     * next line that closes a block at the marker line's indentation.
     */
    public SourceLocation locate(CommitSha commit, RepoPath path, String marker) {
        String text = new String(
                git.blob(commit, path).orElseThrow(() -> new IllegalArgumentException("no " + path + " at " + commit)),
                StandardCharsets.UTF_8);
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].contains(marker)) {
                continue;
            }
            String indent = lines[i].substring(
                    0, lines[i].length() - lines[i].stripLeading().length());
            if (lines[i].strip().endsWith(";")) {
                return new SourceLocation(path, LineRange.of(i + 1, i + 1));
            }
            for (int j = i + 1; j < lines.length; j++) {
                if (lines[j].startsWith(indent + "}")) {
                    return new SourceLocation(path, LineRange.of(i + 1, j + 1));
                }
            }
        }
        throw new IllegalArgumentException("no " + marker + " in " + path + " at " + commit);
    }

    /** A call site. */
    public static CallSite site(String caller, String callee, String path, int line, int depth) {
        return site(caller, callee, path, line, depth, Confidence.RESOLVED, Optional.empty());
    }

    /** A call site with a confidence and a via mark. */
    public static CallSite site(
            String caller, String callee, String path, int line, int depth, Confidence c, Optional<String> via) {
        return new CallSite(
                SymbolId.of(caller),
                SymbolId.of(callee),
                RepoPath.of(path),
                line,
                ReferenceKind.CALL,
                c,
                via.map(SymbolId::of),
                depth);
    }

    /** An entry point. */
    public static EntryPointFact entry(String symbol, EntryPointKind kind, String name) {
        return new EntryPointFact(SymbolId.of(symbol), kind, name, false, Map.of());
    }
}
