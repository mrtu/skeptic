package dev.joao.skeptic.overlay.read;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.overlay.internal.read.ModuleData;
import dev.joao.skeptic.overlay.internal.read.ModuleData.Entry;
import dev.joao.skeptic.overlay.internal.read.ModuleData.FindingData;
import dev.joao.skeptic.overlay.internal.read.ModuleData.FlagData;
import dev.joao.skeptic.overlay.internal.read.ModuleData.SurfaceData;
import dev.joao.skeptic.overlay.internal.read.OverlayLoader;
import dev.joao.skeptic.overlay.internal.read.OverlaySymbolName;
import dev.joao.skeptic.overlay.internal.read.SafeFiles;
import dev.joao.skeptic.overlay.internal.read.Snapshot;
import dev.joao.skeptic.overlay.internal.read.Staleness;
import dev.joao.skeptic.overlay.internal.read.SymbolJoin;
import dev.joao.skeptic.overlay.internal.read.Text;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Reads the overlay checkout (DESIGN §9.6): {@code global-index.yaml} and each module's {@code .ai/index.json},
 * {@code meta.json}, {@code deps.json}, {@code findings.json} and {@code surfaces.json}. Entries are joined to index
 * symbols at the viewed commit and marked stale when their file changed since the overlay commit.
 *
 * <p>Files are loaded on the first query, and checked for changes (modification time and size) at most once per
 * {@link OverlayLimits#reloadInterval()} on the injected clock. A file that fails to parse is skipped, or keeps its last
 * good version, with an error in {@link #status()}. A {@code global-index.yaml} that fails keeps the whole last good
 * state.
 *
 * <p>Everything read is untrusted (DESIGN §14): files are size-capped and never read through a link out of the
 * checkout, entry counts are capped, and text is cleaned of control characters and cut.
 *
 * <p>Thread-safe. Queries share one immutable state, swapped on reload. A reload runs in one query at a time, outside
 * any lock the other queries need, so they answer from the last state meanwhile.
 */
public final class OverlayReader implements OverlayQuery, OverlaySurfaces {
    private final Clock clock;
    private final OverlayLimits limits;
    private final OverlayLoader loader;
    private final SymbolJoin join;
    private final Staleness staleness;

    /** Held while loading, never by a query that has a state to answer from. */
    private final ReentrantLock reloadLock = new ReentrantLock();

    /** Guards {@link #lastCheck}, and is held only to read and set it. */
    private final Object checkLock = new Object();

    private volatile Optional<Snapshot> state = Optional.empty();
    private Instant lastCheck = Instant.MIN;

    /**
     * @param checkout the overlay checkout's root, holding {@code global-index.yaml}
     * @param git Skeptic's main clone, for the overlay commit and staleness
     * @param facts the index, for the join
     */
    public OverlayReader(Path checkout, GitObjects git, CodeFacts facts, Clock clock, OverlayLimits limits) {
        this.clock = clock;
        this.limits = limits;
        this.loader = new OverlayLoader(new SafeFiles(checkout, limits.maxFileBytes()), limits, git);
        this.join = new SymbolJoin(facts);
        this.staleness = new Staleness(git, limits.maxCompareBytes());
    }

    public OverlayReader(Path checkout, GitObjects git, CodeFacts facts, Clock clock) {
        this(checkout, git, facts, clock, OverlayLimits.defaults());
    }

    /**
     * The state to answer from, loading or reloading first when due. Only the first load makes a query wait. A reload
     * runs in the one query that found it due, outside any lock other queries take: they answer from the last state
     * meanwhile.
     */
    private Snapshot current() {
        Optional<Snapshot> s = state;
        if (s.isEmpty()) {
            return firstLoad();
        }
        Instant now = clock.instant();
        if (!due(now) || !reloadLock.tryLock()) {
            return s.get();
        }
        try {
            Snapshot next = refreshed(state.orElseThrow(), now);
            state = Optional.of(next);
            return next;
        } finally {
            reloadLock.unlock();
        }
    }

    private Snapshot firstLoad() {
        reloadLock.lock();
        try {
            Optional<Snapshot> s = state;
            if (s.isPresent()) {
                return s.get();
            }
            Instant now = clock.instant();
            synchronized (checkLock) {
                lastCheck = now;
            }
            Snapshot loaded = loader.load(Optional.empty(), now);
            state = Optional.of(loaded);
            return loaded;
        } finally {
            reloadLock.unlock();
        }
    }

    /**
     * Whether a check is due, marking it done when it is. A clock set back before the last check restarts the
     * interval from now, so a clock that went back never stops reloads.
     */
    private boolean due(Instant now) {
        synchronized (checkLock) {
            if (now.isBefore(lastCheck)) {
                lastCheck = now;
                return false;
            }
            if (now.isBefore(lastCheck.plus(limits.reloadInterval()))) {
                return false;
            }
            lastCheck = now;
            return true;
        }
    }

    private Snapshot refreshed(Snapshot s, Instant now) {
        if (!loader.stamps(s).equals(s.stamps())) {
            return loader.load(Optional.of(s), now);
        }
        if (s.commit().unresolved()) {
            // The main clone may have fetched a module's commit since
            return s.withCommit(loader.commit(s.modules()));
        }
        return s;
    }

    /** What is loaded, the overlay commit's disagreements, and every error. */
    public OverlayStatus status() {
        Snapshot s = current();
        List<OverlayStatus.LoadError> errors = new ArrayList<>(s.errors());
        s.reloadError().ifPresent(errors::add);
        return new OverlayStatus(
                s.loadedAt(),
                s.modules().size(),
                s.commit().commit(),
                s.commit().issues(),
                errors);
    }

    @Override
    public Optional<CommitSha> overlayCommit() {
        return current().commit().commit();
    }

    /** The module whose scope path is the longest prefix of the path (DESIGN §10). */
    @Override
    public Optional<String> moduleOf(RepoPath path) {
        return current().moduleOf(path).map(m -> m.decl().name());
    }

    /**
     * Contract, logic, flags and open findings of every overlay entry joined to the symbol. Each note's symbol is the
     * one asked for. A note joined by name only says so ({@link OverlayNote#byName}, OVL1-11). Whether a join is
     * ambiguous is in {@link #symbol}.
     */
    @Override
    public List<OverlayNote> forSymbol(SymbolId symbol, CommitSha viewed) {
        Set<OverlayNote> notes = new LinkedHashSet<>();
        // Entries of one module, name and file give the same finding notes: each such set is added once
        Set<List<Object>> findingsAdded = new HashSet<>();
        for (SymbolOverlay o : symbol(symbol, viewed)) {
            Optional<SymbolId> id = Optional.of(symbol);
            // A join by name only is a guess, and the note says so (OVL1-11)
            boolean byName = o.join() == JoinKind.NAME;
            o.contract()
                    .ifPresent(t ->
                            notes.add(new OverlayNote(o.module(), "contract", id, o.file(), t, o.stale(), byName)));
            o.logic()
                    .ifPresent(
                            t -> notes.add(new OverlayNote(o.module(), "logic", id, o.file(), t, o.stale(), byName)));
            for (OverlayFlag f : o.flags()) {
                notes.add(flagNote(o.module(), id, f, o.file(), byName));
            }
            if (findingsAdded.add(List.of(o.module(), o.overlaySymbol(), o.file(), byName))) {
                for (OverlayFinding f : o.findings()) {
                    notes.add(findingNote(f, id, o.file(), byName));
                }
            }
        }
        return List.copyOf(notes);
    }

    /**
     * The module's flags, open findings and surfaces ({@code route}, {@code gql-type}, {@code gql-field}). Contract
     * and logic stay per symbol. A note's symbol is the overlay's own, which may lack parameters.
     */
    @Override
    public List<OverlayNote> forModule(String module, CommitSha viewed) {
        Snapshot s = current();
        Optional<ModuleData> m = s.module(module);
        if (m.isEmpty()) {
            return List.of();
        }
        Optional<CommitSha> commit = s.commit().of(module);
        Set<OverlayNote> notes = new LinkedHashSet<>();
        for (Entry e : m.get().entries()) {
            for (FlagData f : e.flags()) {
                notes.add(flagNote(module, symbolId(e.raw()), flag(commit, e, f, viewed), e.file(), false));
            }
        }
        for (FindingData f : m.get().findings()) {
            if (OverlayFinding.isOpen(f.status())) {
                notes.add(findingNote(
                        finding(commit, module, f, viewed),
                        f.symbol().flatMap(OverlayReader::symbolId),
                        Optional.empty(),
                        false));
            }
        }
        for (SurfaceData surface : m.get().surfaces()) {
            notes.add(new OverlayNote(
                    module,
                    surface.kind(),
                    Optional.empty(),
                    Optional.of(surface.file()),
                    surface.label(),
                    staleness.stale(commit, Optional.of(surface.file()), viewed)));
        }
        return List.copyOf(notes);
    }

    /**
     * Every overlay entry joined to the symbol, with what the {@code overlay} MCP tool and the Symbol panel show: the
     * join kind, overloads marked ambiguous, open findings on the symbol, and the module's {@code reviewedAt}.
     */
    public List<SymbolOverlay> symbol(SymbolId symbol, CommitSha viewed) {
        Snapshot s = current();
        Optional<OverlaySymbolName> asked = OverlaySymbolName.parse(symbol.value());
        List<SymbolOverlay> out = new ArrayList<>();
        // The findings depend on the module and the entry's name only, so entries of one name share them
        Map<List<Object>, List<OverlayFinding>> findingsOf = new HashMap<>();
        for (SymbolJoin.Match m : join.matches(s, symbol, viewed)) {
            Entry e = m.entry();
            String module = m.module().decl().name();
            Optional<CommitSha> commit = s.commit().of(module);
            List<OverlayFlag> flags =
                    e.flags().stream().map(f -> flag(commit, e, f, viewed)).toList();
            List<OverlayFinding> findings = findingsOf.computeIfAbsent(
                    List.of(module, e.name()),
                    k -> List.copyOf(s.openFindings(e.name().key()).stream()
                            .filter(f -> f.module().decl().name().equals(module) && sameSymbol(f.name(), e, asked))
                            .map(f -> finding(commit, module, f.finding(), viewed))
                            .toList()));
            out.add(new SymbolOverlay(
                    module,
                    e.raw(),
                    symbol,
                    m.file(),
                    e.contract(),
                    e.logic(),
                    flags,
                    findings,
                    staleness.stale(commit, m.file(), viewed),
                    m.module().meta().reviewedAt(),
                    m.join(),
                    m.ambiguous()));
        }
        return out;
    }

    /** One module: scope, provenance, dependencies, flags, open findings and surfaces. Empty for an unknown module. */
    public Optional<ModuleOverlay> module(String name, CommitSha viewed) {
        Snapshot s = current();
        Optional<CommitSha> commit = s.commit().of(name);
        return s.module(name)
                .map(m -> new ModuleOverlay(
                        name,
                        m.decl().scopes(),
                        m.meta().sourceHash(),
                        m.meta().reviewedAt(),
                        m.dependencies(),
                        m.entries().stream()
                                .flatMap(e -> e.flags().stream().map(f -> flag(commit, e, f, viewed)))
                                .toList(),
                        m.findings().stream()
                                .filter(f -> OverlayFinding.isOpen(f.status()))
                                .map(f -> finding(commit, name, f, viewed))
                                .toList(),
                        m.surfaces().stream().flatMap(x -> x.typed().stream()).toList(),
                        m.entries().size()));
    }

    /** The names of the loaded modules, in {@code global-index.yaml} order. */
    public List<String> modules() {
        return current().modules().stream().map(m -> m.decl().name()).toList();
    }

    @Override
    public List<OverlaySurface> surfaces() {
        return current().modules().stream()
                .flatMap(m -> m.surfaces().stream())
                .flatMap(x -> x.typed().stream())
                .toList();
    }

    private OverlayFlag flag(Optional<CommitSha> commit, Entry e, FlagData f, CommitSha viewed) {
        Optional<RepoPath> file = f.location().map(OverlayEvidence::file).or(e::file);
        return new OverlayFlag(e.raw(), f.note(), f.evidence(), f.location(), staleness.stale(commit, file, viewed));
    }

    private OverlayFinding finding(Optional<CommitSha> commit, String module, FindingData f, CommitSha viewed) {
        boolean stale = f.evidence().isEmpty()
                || f.evidence().stream()
                        .map(OverlayEvidence::file)
                        .distinct()
                        .anyMatch(file -> staleness.stale(commit, Optional.of(file), viewed));
        return new OverlayFinding(
                f.id(), module, f.status(), f.summary(), f.kind(), f.severity(), f.symbol(), f.evidence(), stale);
    }

    private OverlayNote flagNote(
            String module, Optional<SymbolId> symbol, OverlayFlag f, Optional<RepoPath> file, boolean byName) {
        String text = f.evidence().isEmpty() ? f.note() : f.note() + " (evidence: " + f.evidence() + ")";
        return new OverlayNote(
                module,
                "flag",
                symbol,
                f.location().map(OverlayEvidence::file).or(() -> file),
                Text.clean(text, limits.maxNoteChars()),
                f.stale(),
                byName);
    }

    private OverlayNote findingNote(
            OverlayFinding f, Optional<SymbolId> symbol, Optional<RepoPath> file, boolean byName) {
        String text = f.id() + " [" + f.status() + "] " + f.summary();
        return new OverlayNote(
                f.module(),
                "finding",
                symbol,
                f.evidence().stream().findFirst().map(OverlayEvidence::file).or(() -> file),
                Text.clean(text, limits.maxNoteChars()),
                f.stale(),
                byName);
    }

    /**
     * Whether a finding is on the entry's symbol and, when it names parameters, on the overload asked for: an entry
     * without parameters joins every overload, a finding written for one does not.
     */
    private static boolean sameSymbol(OverlaySymbolName finding, Entry e, Optional<OverlaySymbolName> asked) {
        return finding.key().equals(e.name().key())
                && finding.sameParams(e.name())
                && asked.map(finding::sameParams).orElse(true);
    }

    private static Optional<SymbolId> symbolId(String raw) {
        try {
            return Optional.of(SymbolId.of(raw));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
