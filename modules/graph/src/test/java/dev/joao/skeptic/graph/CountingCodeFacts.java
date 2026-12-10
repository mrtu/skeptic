package dev.joao.skeptic.graph;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * {@link CodeFacts} that counts the calls made to it, to check how much work a query does. A {@link #snapshot} is
 * counted too and hands the query the facts given as {@code view}, so a test can tell reads made through the snapshot
 * from reads made around it.
 */
final class CountingCodeFacts implements CodeFacts {
    private final CodeFacts facts;
    private final Optional<CodeFacts> view;
    private final Map<String, Integer> calls = new ConcurrentHashMap<>();

    CountingCodeFacts(CodeFacts facts) {
        this.facts = facts;
        this.view = Optional.empty();
    }

    /** Facts whose snapshots read through {@code view}. */
    CountingCodeFacts(CodeFacts facts, CodeFacts view) {
        this.facts = facts;
        this.view = Optional.of(view);
    }

    /** Calls that read facts, snapshots left out. */
    int reads() {
        return calls() - calls("snapshot");
    }

    int calls() {
        return calls.values().stream().mapToInt(Integer::intValue).sum();
    }

    int calls(String method) {
        return calls.getOrDefault(method, 0);
    }

    void reset() {
        calls.clear();
    }

    private void count(String method) {
        calls.merge(method, 1, Integer::sum);
    }

    @Override
    public Optional<IndexStatus> status(CommitSha commit) {
        count("status");
        return facts.status(commit);
    }

    @Override
    public Optional<SymbolFact> symbol(CommitSha commit, SymbolId id) {
        count("symbol");
        return facts.symbol(commit, id);
    }

    @Override
    public Optional<SymbolId> symbolAt(CommitSha commit, RepoPath path, int line, int column) {
        count("symbolAt");
        return facts.symbolAt(commit, path, line, column);
    }

    @Override
    public Optional<ReferenceFact> referenceAt(CommitSha commit, RepoPath path, int line, int column) {
        count("referenceAt");
        return facts.referenceAt(commit, path, line, column);
    }

    @Override
    public List<ReferenceFact> referencesIn(CommitSha commit, RepoPath path) {
        count("referencesIn");
        return facts.referencesIn(commit, path);
    }

    @Override
    public List<SymbolFact> symbolsIn(CommitSha commit, RepoPath path) {
        count("symbolsIn");
        return facts.symbolsIn(commit, path);
    }

    @Override
    public Stream<SymbolFact> symbols(CommitSha commit) {
        count("symbols");
        return facts.symbols(commit);
    }

    @Override
    public Stream<ReferenceFact> references(CommitSha commit) {
        count("references");
        return facts.references(commit);
    }

    @Override
    public Stream<ReferenceFact> references(CommitSha commit, Set<ReferenceKind> kinds) {
        count("referencesOfKinds");
        Duration pause = slowBulkReads;
        if (!pause.isZero()) {
            try {
                Thread.sleep(pause);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return facts.references(commit, kinds);
    }

    private volatile Duration slowBulkReads = Duration.ZERO;

    /** Makes every {@link #references(CommitSha, Set)} wait so long before it answers, so parallel calls overlap. */
    void slowBulkReads(Duration pause) {
        slowBulkReads = pause;
    }

    @Override
    public List<ReferenceFact> referencesTo(CommitSha commit, SymbolId id, int limit) {
        count("referencesToLimited");
        return facts.referencesTo(commit, id, limit);
    }

    @Override
    public List<SymbolFact> methodsAnnotated(CommitSha commit, Set<String> simpleNames) {
        count("methodsAnnotated");
        return facts.methodsAnnotated(commit, simpleNames);
    }

    @Override
    public <T> T snapshot(Function<CodeFacts, T> query) {
        count("snapshot");
        mostOpen.accumulateAndGet(open.incrementAndGet(), Math::max);
        try {
            return query.apply(view.orElse(this));
        } finally {
            open.decrementAndGet();
        }
    }

    private final java.util.concurrent.atomic.AtomicInteger open = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger mostOpen = new java.util.concurrent.atomic.AtomicInteger();

    /** The most snapshots open at once, each a read connection a real index holds. */
    int mostSnapshotsOpen() {
        return mostOpen.get();
    }

    @Override
    public List<SymbolFact> search(CommitSha commit, String query, int limit) {
        count("search");
        return facts.search(commit, query, limit);
    }

    @Override
    public List<ReferenceFact> referencesTo(CommitSha commit, SymbolId id) {
        count("referencesTo");
        return facts.referencesTo(commit, id);
    }

    @Override
    public List<ReferenceFact> referencesFrom(CommitSha commit, SymbolId id) {
        count("referencesFrom");
        return facts.referencesFrom(commit, id);
    }

    @Override
    public Set<SymbolId> overriddenBy(CommitSha commit, SymbolId id) {
        count("overriddenBy");
        return facts.overriddenBy(commit, id);
    }

    @Override
    public Set<SymbolId> overrides(CommitSha commit, SymbolId id) {
        count("overrides");
        return facts.overrides(commit, id);
    }

    @Override
    public List<EntryPointFact> entryPoints(CommitSha commit) {
        count("entryPoints");
        return facts.entryPoints(commit);
    }
}
