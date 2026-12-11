package dev.joao.skeptic.app.api.code;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.ADDED;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.HOSTILE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.graph.GraphCodeIntel;
import dev.joao.skeptic.graph.GraphLimits;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Index facts over {@code WorkspaceFixture}'s commits: {@code head} and {@code base} (the merge-base) are indexed,
 * {@code tip} is not. A status can be forced per commit, to show an index that is running or failed while its facts
 * would still answer. Results are cut at {@link #MAX_RESULTS}.
 *
 * <p>At both commits: {@code a.Api#handle()} is a REST entry point and calls {@code a.Port#go()}, which
 * {@code a.Service#go()} implements. {@code a.Service#run()} calls {@code helper()} and {@code java.util.List#size()},
 * {@code a.Hot#hot()} has five callers and {@code a.Hot#fan()} five callees, {@code a.Three#three()} has exactly
 * {@link #MAX_RESULTS} callers, {@code a.Three#fan()} as many callees and {@code a.Three#over()} as many overrides,
 * {@code a.Hot#over()} has five overrides,
 * and {@code a.Deep#d0()} is eight calls below an entry point. Only at head does {@code handle()} call
 * {@code run()}, and only at base does {@code run()} call {@code a.Service#old()}.
 */
public final class CodeFixture {

    static final int MAX_RESULTS = 3;

    static final String API = "a.Api#handle()";
    static final String PORT_GO = "a.Port#go()";
    static final String SERVICE_GO = "a.Service#go()";
    static final String RUN = "a.Service#run()";
    static final String HELPER = "a.Service#helper()";
    static final String DOCUMENTED = "a.Service#documented()";
    static final String LONELY = "a.Service#lonely()";
    static final String OLD = "a.Service#old()";
    static final String SIZE = "java.util.List#size()";
    static final String HOT = "a.Hot#hot()";
    static final String FAN = "a.Hot#fan()";
    static final String HOT_PATH = "src/main/java/a/Hot.java";
    static final String HOT_OVER = "a.Hot#over()";
    static final String THREE = "a.Three#three()";
    static final String THREE_FAN = "a.Three#fan()";
    static final String THREE_OVER = "a.Three#over()";
    static final String THREE_PATH = "src/main/java/a/Three.java";
    static final String DEEP_PATH = "src/main/java/a/Deep.java";
    static final String TEST_PATH = "src/test/java/a/ServiceTest.java";

    static final String WRAP_PATH = "src/main/java/a/Wrap.java";

    /** A wrapper (GRF-2): {@code a.Api#wrapped()} names it in its {@code detail.wrapper}. */
    static final String SYNC = "a.Wrap#sync()";

    /** Called only from inside {@link #SYNC}'s lambda. */
    static final String WRAP_LOG = "a.Wrap#log()";

    static final String WRAPPED = "a.Api#wrapped()";

    /** A method annotated {@code @Test} that calls {@code documented()}. */
    static final String TEST_DOCUMENTS = "a.ServiceTest#documents()";

    /** {@code a.Deep#d<i>()} calls {@code d<i-1>()}, and {@code d8()} is a process entry point. */
    static String deep(int i) {
        return "a.Deep#d" + i + "()";
    }

    /** The line of {@code run()}'s call to {@code helper()}, columns 1 to 9. */
    static final int HELPER_CALL = 5;

    /** The line of {@code run()}'s call to {@code List.size()}. */
    static final int SIZE_CALL = 6;

    static final InMemoryCodeFacts FACTS = new InMemoryCodeFacts();

    static final StatusOverride CODE = new StatusOverride(FACTS);

    static {
        commit(sha("head"), true);
        commit(sha("base"), false);
    }

    private CodeFixture() {}

    private static void commit(CommitSha commit, boolean head) {
        InMemoryCodeFacts.CommitFacts at = FACTS.at(commit)
                .type("a.Service", SERVICE, 1, 40)
                .method(RUN, SERVICE, 3, 10)
                .method(HELPER, SERVICE, 12, 15)
                .method(SERVICE_GO, SERVICE, 17, 19)
                .method(LONELY, SERVICE, 21, 23)
                .symbol(new SymbolFact(
                        SymbolId.of(DOCUMENTED),
                        SymbolKind.METHOD,
                        "documented",
                        "public void documented()",
                        Optional.of(HOSTILE),
                        new SourceLocation(RepoPath.of(SERVICE), LineRange.of(25, 28)),
                        new NamePosition(26, 17, 27),
                        Optional.of(SymbolId.of("a.Service")),
                        Set.of("public", "final"),
                        List.of("java.lang.Deprecated")))
                .iface("a.Port", ADDED, 1, 5)
                .method(PORT_GO, ADDED, 2, 2)
                .type("a.Api", ADDED, 7, 20)
                .method(API, ADDED, 8, 12)
                .type("a.Hot", HOT_PATH, 1, 60)
                .method(HOT, HOT_PATH, 2, 4)
                .method(FAN, HOT_PATH, 6, 14)
                .override(SERVICE_GO, PORT_GO)
                .entryPoint(new EntryPointFact(
                        SymbolId.of(API), EntryPointKind.REST, "GET /api/a", false, Map.of("verb", "GET")))
                .call(RUN, HELPER, SERVICE, HELPER_CALL)
                .reference(new ReferenceFact(
                        SymbolId.of(RUN),
                        SymbolId.of(SIZE),
                        ReferenceKind.CALL,
                        RepoPath.of(SERVICE),
                        SIZE_CALL,
                        5,
                        SIZE_CALL,
                        9,
                        Confidence.RESOLVED))
                .call(API, PORT_GO, ADDED, 10);
        for (int i = 1; i <= 5; i++) {
            String caller = "a.Hot#c" + i + "()";
            at.method(caller, HOT_PATH, 20 + 3 * i, 21 + 3 * i)
                    .call(caller, HOT, HOT_PATH, 21 + 3 * i)
                    .call(FAN, "a.Hot#t" + i + "()", HOT_PATH, 6 + i);
        }
        at.method(HOT_OVER, HOT_PATH, 16, 16);
        for (int i = 1; i <= 5; i++) {
            String sub = "a.Hot$S" + i + "#over()";
            at.method(sub, HOT_PATH, 40 + i, 40 + i).override(sub, HOT_OVER);
        }
        at.type("a.Three", THREE_PATH, 1, 60)
                .method(THREE, THREE_PATH, 2, 4)
                .method(THREE_FAN, THREE_PATH, 6, 10)
                .method(THREE_OVER, THREE_PATH, 12, 12);
        for (int i = 1; i <= MAX_RESULTS; i++) {
            String caller = "a.Three#c" + i + "()";
            String sub = "a.Three$S" + i + "#over()";
            at.method(caller, THREE_PATH, 20 + 3 * i, 21 + 3 * i)
                    .call(caller, THREE, THREE_PATH, 21 + 3 * i)
                    .call(THREE_FAN, "a.Three#t" + i + "()", THREE_PATH, 6 + i)
                    .method(sub, THREE_PATH, 40 + i, 40 + i)
                    .override(sub, THREE_OVER);
        }
        at.type("a.Deep", DEEP_PATH, 1, 40)
                .method(deep(0), DEEP_PATH, 2, 2)
                .entryPoint(deep(8), EntryPointKind.MAIN, "Main a.Deep");
        for (int i = 1; i <= 8; i++) {
            at.method(deep(i), DEEP_PATH, 2 + 3 * i, 3 + 3 * i).call(deep(i), deep(i - 1), DEEP_PATH, 3 + 3 * i);
        }
        // A wrapper of one REST entry point, whose lambda calls log() (GRF-2)
        at.type("a.Wrap", WRAP_PATH, 1, 20)
                .method(SYNC, WRAP_PATH, 2, 8)
                .symbol(SymbolKind.LAMBDA, SYNC + "$lambda1", WRAP_PATH, 4, 6)
                .method(WRAP_LOG, WRAP_PATH, 10, 12)
                .reference(new ReferenceFact(
                        SymbolId.of(SYNC),
                        SymbolId.of(SYNC + "$lambda1"),
                        ReferenceKind.CONTAINS_LAMBDA,
                        RepoPath.of(WRAP_PATH),
                        4,
                        10,
                        4,
                        20,
                        Confidence.RESOLVED))
                .call(SYNC + "$lambda1", WRAP_LOG, WRAP_PATH, 5)
                .method(WRAPPED, ADDED, 14, 16)
                .entryPoint(new EntryPointFact(
                        SymbolId.of(WRAPPED),
                        EntryPointKind.REST,
                        "GET /api/wrapped",
                        false,
                        Map.of("verb", "GET", "wrapper", SYNC)));
        // A JUnit test of documented(): the index records no TEST entry points, so it is a test by its annotation
        at.type("a.ServiceTest", TEST_PATH, 1, 20)
                .symbol(new SymbolFact(
                        SymbolId.of(TEST_DOCUMENTS),
                        SymbolKind.METHOD,
                        "documents",
                        "void documents()",
                        Optional.empty(),
                        new SourceLocation(RepoPath.of(TEST_PATH), LineRange.of(3, 6)),
                        new NamePosition(4, 10, 19),
                        Optional.of(SymbolId.of("a.ServiceTest")),
                        Set.of(),
                        List.of("org.junit.jupiter.api.Test")))
                .call(TEST_DOCUMENTS, DOCUMENTED, TEST_PATH, 5);
        if (head) {
            at.call(API, RUN, ADDED, 9);
        } else {
            at.method(OLD, SERVICE, 30, 32).call(RUN, OLD, SERVICE, 7);
        }
    }

    /** The beans the code endpoints read, over these facts. */
    @TestConfiguration(proxyBeanMethods = false)
    public static class Beans {
        @Bean
        @Primary
        CodeFacts fixtureCodeFacts() {
            return CODE;
        }

        @Bean
        @Primary
        GraphLimits fixtureGraphLimits() {
            return new GraphLimits(16, MAX_RESULTS, 1_000);
        }

        @Bean
        @Primary
        CodeIntel fixtureCodeIntel() {
            return new GraphCodeIntel(CODE, fixtureGraphLimits());
        }
    }

    /** {@link InMemoryCodeFacts}, whose status can be forced per commit. Every other answer is the facts'. */
    static final class StatusOverride implements CodeFacts {
        private final CodeFacts facts;
        private final Map<CommitSha, IndexStatus> forced;

        /** Commits read as pruned by every read made outside a snapshot, as a prune landing mid-request reads. */
        private final Set<CommitSha> prunedAround;

        /** False for the view a snapshot hands its query, which sees no prune made around it. */
        private final boolean outside;

        StatusOverride(CodeFacts facts) {
            this(facts, new ConcurrentHashMap<>(), ConcurrentHashMap.newKeySet(), true);
        }

        private StatusOverride(
                CodeFacts facts, Map<CommitSha, IndexStatus> forced, Set<CommitSha> prunedAround, boolean outside) {
            this.facts = facts;
            this.forced = forced;
            this.prunedAround = prunedAround;
            this.outside = outside;
        }

        /**
         * Reads made outside a snapshot find {@code commit} pruned, while a snapshot still reads it as it was: what a
         * request that read its index state apart from its search would see when a prune lands between them.
         */
        void prunedAroundSnapshots(CommitSha commit) {
            prunedAround.add(commit);
        }

        /** While set, a snapshot finds every read connection busy, as a pool whose readers all hold long queries. */
        volatile boolean busy;

        /** While set, a status read fails with it, as an unreadable {@code index.db} would. */
        volatile @org.jspecify.annotations.Nullable RuntimeException broken;

        @Override
        public <T> T snapshot(java.util.function.Function<CodeFacts, T> query) {
            if (busy) {
                throw new IndexBusyException("every read connection is busy", new RuntimeException("timeout"));
            }
            return query.apply(outside ? new StatusOverride(facts, forced, prunedAround, false) : this);
        }

        void force(CommitSha commit, IndexStatus.State state, double resolutionRate, Map<String, Integer> unresolved) {
            forced.put(commit, new IndexStatus(commit, state, 7, resolutionRate, unresolved));
        }

        /** A ready status whose run skipped {@code skippedUnits} source files. */
        void forceSkipped(CommitSha commit, int skippedUnits) {
            forced.put(commit, new IndexStatus(commit, IndexStatus.State.READY, 7, 1.0, Map.of(), skippedUnits, 1));
        }

        void reset() {
            forced.clear();
            prunedAround.clear();
            busy = false;
            broken = null;
            ONLY_MAIN.set(false);
        }

        @Override
        public Optional<IndexStatus> status(CommitSha commit) {
            RuntimeException failure = broken;
            if (failure != null) {
                throw failure;
            }
            if (busy) {
                // A read outside a snapshot finds the pool busy too, as SqliteCodeFacts' own reads do
                throw new IndexBusyException("every read connection is busy", new RuntimeException("timeout"));
            }
            if (outside && prunedAround.contains(commit)) {
                return Optional.empty();
            }
            IndexStatus status = forced.get(commit);
            return status != null ? Optional.of(status) : facts.status(commit);
        }

        @Override
        public Optional<SymbolFact> symbol(CommitSha commit, SymbolId id) {
            return facts.symbol(commit, id);
        }

        @Override
        public Optional<SymbolId> symbolAt(CommitSha commit, RepoPath path, int line, int column) {
            return facts.symbolAt(commit, path, line, column);
        }

        @Override
        public Optional<ReferenceFact> referenceAt(CommitSha commit, RepoPath path, int line, int column) {
            return facts.referenceAt(commit, path, line, column);
        }

        @Override
        public List<ReferenceFact> referencesIn(CommitSha commit, RepoPath path) {
            return facts.referencesIn(commit, path);
        }

        @Override
        public List<SymbolFact> symbolsIn(CommitSha commit, RepoPath path) {
            return facts.symbolsIn(commit, path);
        }

        @Override
        public Stream<SymbolFact> symbols(CommitSha commit) {
            return facts.symbols(commit);
        }

        @Override
        public Stream<ReferenceFact> references(CommitSha commit) {
            return facts.references(commit);
        }

        @Override
        public List<SymbolFact> search(CommitSha commit, String query, int limit) {
            return facts.search(commit, query, limit);
        }

        @Override
        public List<ReferenceFact> referencesTo(CommitSha commit, SymbolId id) {
            return facts.referencesTo(commit, id);
        }

        @Override
        public List<ReferenceFact> referencesFrom(CommitSha commit, SymbolId id) {
            return facts.referencesFrom(commit, id);
        }

        @Override
        public Set<SymbolId> overriddenBy(CommitSha commit, SymbolId id) {
            return facts.overriddenBy(commit, id);
        }

        @Override
        public Set<SymbolId> overrides(CommitSha commit, SymbolId id) {
            return facts.overrides(commit, id);
        }

        @Override
        public List<EntryPointFact> entryPoints(CommitSha commit) {
            List<EntryPointFact> all = facts.entryPoints(commit);
            return ONLY_MAIN.get()
                    ? all.stream().filter(e -> e.kind() == EntryPointKind.MAIN).toList()
                    : all;
        }

        /** While set, the index records only {@code main} entry points, as until IDX-2. Shared by a snapshot's view. */
        static final java.util.concurrent.atomic.AtomicBoolean ONLY_MAIN =
                new java.util.concurrent.atomic.AtomicBoolean();
    }
}
