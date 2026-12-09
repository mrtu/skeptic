package dev.joao.skeptic.mcp.nav;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CalleeResult;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.GraphDiff;
import dev.joao.skeptic.core.code.Hover;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.OverrideResult;
import dev.joao.skeptic.core.code.PathResult;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.ReferenceResult;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.core.testing.StubCodeIntel;
import dev.joao.skeptic.mcp.read.ReadTools;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Two reviews, A and B, each with its own merge-base and head, indexed in {@link InMemoryCodeFacts} with a
 * {@link StubCodeIntel} answering for review A's symbols. Every commit either port is asked about is recorded, and a
 * commit's index state can be set to missing, indexing or failed. Review A's test methods are annotated
 * {@code @Test}, and are {@code TEST} entry points unless the fixture is built without them, as an index before IDX-2
 * has it. Review C's head has no Java file, as a failed file listing reads.
 */
final class NavFixture {
    static final String SERVICE = "src/main/java/io/x/Service.java";
    static final String CONTROLLER = "src/main/java/io/x/Controller.java";
    static final String TEST = "src/test/java/io/x/ServiceTest.java";

    static final SymbolId RUN = SymbolId.of("io.x.Service#run()");
    static final SymbolId FAST_RUN = SymbolId.of("io.x.FastService#run()");
    static final SymbolId API_RUN = SymbolId.of("io.x.Api#run()");
    static final SymbolId HELPER = SymbolId.of("io.x.Service#helper(java.lang.String)");
    static final SymbolId HANDLE = SymbolId.of("io.x.Controller#handle()");
    static final SymbolId LEGACY = SymbolId.of("io.x.Legacy#call()");
    static final SymbolId TEST_RUNS = SymbolId.of("io.x.ServiceTest#runs()");
    static final SymbolId TEST_LAMBDA = SymbolId.of("io.x.ServiceTest#usesLambda()");
    static final SymbolId OLD = SymbolId.of("io.x.Old#gone()");
    static final SymbolId ONLY_IN_B = SymbolId.of("io.y.Secret#hidden()");

    final ObjectMapper mapper = new ObjectMapper();
    final InMemoryGit git = InMemoryGit.of(new RepoSpec(
            List.of(
                    new RepoSpec.CommitSpec("a-base", List.of(), Map.of(SERVICE, "class Service {}\n")),
                    new RepoSpec.CommitSpec(
                            "a-head",
                            List.of("a-base"),
                            Map.of(
                                    SERVICE,
                                    "class Service {}\n",
                                    TEST,
                                    "class ServiceTest {}\n",
                                    "src/test/java/io/x/ServiceIT.java",
                                    "class ServiceIT {}\n",
                                    "src/test/java/io/x/ServiceRetryTest.java",
                                    "class ServiceRetryTest {}\n",
                                    "src/test/java/io/x/OtherTest.java",
                                    "class OtherTest {}\n",
                                    "src/main/java/io/x/ServiceTestSupport.java",
                                    "class ServiceTestSupport {}\n")),
                    new RepoSpec.CommitSpec("b-base", List.of(), Map.of("b.txt", "b\n")),
                    new RepoSpec.CommitSpec(
                            "b-head",
                            List.of("b-base"),
                            Map.of("src/main/java/io/y/SecretTest.java", "class SecretTest {}\n")),
                    new RepoSpec.CommitSpec("c-base", List.of(), Map.of("README.md", "c\n")),
                    new RepoSpec.CommitSpec("c-head", List.of("c-base"), Map.of("README.md", "c2\n"))),
            Map.of()));
    final CommitSha aBase = git.sha("a-base");
    final CommitSha aHead = git.sha("a-head");
    final CommitSha bBase = git.sha("b-base");
    final CommitSha bHead = git.sha("b-head");
    final ReviewScope scopeA =
            new ReviewScope(JobId.of("01JDTEST00000000000000000A"), PrNumber.of(1), aBase, aHead, Set.of());
    final ReviewScope scopeB =
            new ReviewScope(JobId.of("01JDTEST00000000000000000B"), PrNumber.of(2), bBase, bHead, Set.of());
    final CommitSha cBase = git.sha("c-base");
    final CommitSha cHead = git.sha("c-head");
    final ReviewScope scopeC =
            new ReviewScope(JobId.of("01JDTEST00000000000000000C"), PrNumber.of(3), cBase, cHead, Set.of());

    final InMemoryCodeFacts memory = new InMemoryCodeFacts();
    final StateFacts facts = new StateFacts(memory);
    final StubCodeIntel stub = new StubCodeIntel();
    final RecordingIntel intel = new RecordingIntel(stub);
    final Map<CommitSha, List<CompileErrorSource.CompileError>> compileErrors = new HashMap<>();
    /** Reads a path's errors only, as the index store does, so other files' errors never crowd them out. */
    final dev.joao.skeptic.core.code.CompileErrorSource errorSource = (commit, path, limit) -> {
        facts.seen.add(commit);
        return compileErrors.getOrDefault(commit, List.of()).stream()
                .filter(e -> path.isEmpty() || path.get().equals(e.path()))
                .limit(limit)
                .toList();
    };

    NavFixture() {
        this(true);
    }

    /** @param testEntryPoints whether review A's tests are {@code TEST} entry points, as after IDX-2 */
    NavFixture(boolean testEntryPoints) {
        memory.at(aBase).type("io.x.Service", SERVICE, 1, 40).method(RUN.value(), SERVICE, 5, 10);
        memory.at(aHead)
                .iface("io.x.Api", "src/main/java/io/x/Api.java", 1, 10)
                .method(API_RUN.value(), "src/main/java/io/x/Api.java", 3, 3)
                .type("io.x.Service", SERVICE, 1, 40)
                .method(RUN.value(), SERVICE, 5, 10)
                .symbol(new SymbolFact(
                        HELPER,
                        SymbolKind.METHOD,
                        "helper",
                        "String helper(String s)",
                        Optional.of("Helps with <b>things</b>."),
                        new SourceLocation(RepoPath.of(SERVICE), LineRange.of(11, 20)),
                        new NamePosition(13, 12, 18),
                        Optional.of(SymbolId.of("io.x.Service")),
                        Set.of(),
                        List.of()))
                .method(FAST_RUN.value(), "src/main/java/io/x/FastService.java", 3, 8)
                .method(HANDLE.value(), CONTROLLER, 3, 9)
                .call(HANDLE.value(), RUN.value(), CONTROLLER, 5)
                .override(RUN.value(), API_RUN.value())
                .override(FAST_RUN.value(), RUN.value())
                .type("io.x.ServiceTest", TEST, 1, 30)
                .symbol(test(TEST_RUNS, "runs", 4, 8, "org.junit.jupiter.api.Test"))
                .symbol(test(TEST_LAMBDA, "usesLambda", 10, 15, "Test"))
                .symbol(SymbolKind.LAMBDA, TEST_LAMBDA.value() + "$lambda1", TEST, 12, 12)
                .call(TEST_LAMBDA.value() + "$lambda1", HELPER.value(), TEST, 12)
                .reference(new ReferenceFact(
                        HANDLE,
                        SymbolId.of("java.util.List#size()"),
                        ReferenceKind.CALL,
                        RepoPath.of(CONTROLLER),
                        7,
                        10,
                        7,
                        14,
                        Confidence.RESOLVED))
                .entryPoint(HANDLE.value(), EntryPointKind.REST, "POST /api/run");
        if (testEntryPoints) {
            memory.at(aHead)
                    .entryPoint(TEST_RUNS.value(), EntryPointKind.TEST, "Test ServiceTest#runs")
                    .entryPoint(TEST_LAMBDA.value(), EntryPointKind.TEST, "Test ServiceTest#usesLambda");
        }
        memory.at(bBase).type("io.y.Secret", "src/main/java/io/y/Secret.java", 1, 5);
        memory.at(bHead)
                .type("io.y.Secret", "src/main/java/io/y/Secret.java", 1, 9)
                .method(ONLY_IN_B.value(), "src/main/java/io/y/Secret.java", 3, 8);

        stub.callers(
                        FAST_RUN,
                        List.of(
                                site(HANDLE, FAST_RUN, CONTROLLER, 5, Confidence.DISPATCH, Optional.of(RUN), 1),
                                site(
                                        LEGACY,
                                        HANDLE,
                                        "src/main/java/io/x/Legacy.java",
                                        9,
                                        Confidence.NAME,
                                        Optional.empty(),
                                        2)))
                .callers(RUN, List.of(site(HANDLE, RUN, CONTROLLER, 5, Confidence.RESOLVED, Optional.empty(), 1)))
                .callers(
                        HELPER,
                        List.of(
                                site(TEST_RUNS, HELPER, TEST, 6, Confidence.RESOLVED, Optional.empty(), 1),
                                site(RUN, HELPER, SERVICE, 7, Confidence.RESOLVED, Optional.empty(), 1),
                                site(HANDLE, RUN, CONTROLLER, 5, Confidence.RESOLVED, Optional.empty(), 2)))
                .callees(
                        RUN,
                        List.of(
                                site(RUN, HELPER, SERVICE, 7, Confidence.RESOLVED, Optional.empty(), 1),
                                site(RUN, SymbolId.of("?#log(1)"), SERVICE, 8, Confidence.NAME, Optional.empty(), 1)))
                .overrides(
                        RUN,
                        List.of(
                                memory.symbol(aHead, API_RUN).orElseThrow(),
                                memory.symbol(aHead, FAST_RUN).orElseThrow()))
                .paths(
                        HELPER,
                        List.of(new EntryPath(
                                new EntryPointFact(HANDLE, EntryPointKind.REST, "POST /api/run", false, Map.of()),
                                List.of(
                                        site(HANDLE, RUN, CONTROLLER, 5, Confidence.RESOLVED, Optional.empty(), 2),
                                        site(RUN, HELPER, SERVICE, 7, Confidence.DISPATCH, Optional.of(API_RUN), 1)))))
                .definitionAt(
                        RepoPath.of(CONTROLLER), 5, memory.symbol(aHead, HELPER).orElseThrow())
                .graphDiff(new GraphDiff(
                        Set.of(
                                new Edge(RUN, HELPER, ReferenceKind.CALL),
                                new Edge(HANDLE, HELPER, ReferenceKind.METHOD_REF)),
                        Set.of(new Edge(RUN, OLD, ReferenceKind.CALL))));
    }

    /** A test method of {@code ServiceTest}, annotated as written. */
    private static SymbolFact test(SymbolId id, String name, int start, int end, String annotation) {
        return new SymbolFact(
                id,
                SymbolKind.METHOD,
                name,
                "void " + name + "()",
                Optional.empty(),
                new SourceLocation(RepoPath.of(TEST), LineRange.of(start, end)),
                new NamePosition(start, 10, 10 + name.length()),
                Optional.of(SymbolId.of("io.x.ServiceTest")),
                Set.of(),
                List.of(annotation));
    }

    static CallSite site(
            SymbolId caller,
            SymbolId callee,
            String path,
            int line,
            Confidence confidence,
            Optional<SymbolId> via,
            int depth) {
        return new CallSite(caller, callee, RepoPath.of(path), line, ReferenceKind.CALL, confidence, via, depth);
    }

    ToolRegistry registry() {
        return registry(false, ReadTools.DEFAULT_OUTPUT_BUDGET_BYTES);
    }

    ToolRegistry registry(boolean pendingTools, int budget) {
        ToolRegistry registry =
                ReadTools.createRegistry(new InMemoryPrSnapshots(), new InMemoryFactsStore(), git, mapper, budget);
        NavTools.register(registry, intel, facts, git, Optional.of(errorSource), mapper, pendingTools);
        return registry;
    }

    ObjectNode args() {
        return mapper.createObjectNode();
    }

    ObjectNode symbolArgs(SymbolId symbol) {
        return args().put("symbol", symbol.value());
    }

    JsonNode ok(ToolResult result) {
        if (!result.isSuccess()) {
            throw new AssertionError("expected success, got " + result);
        }
        return result.data().orElseThrow();
    }

    /** Sample arguments under which every navigation tool succeeds on review A. */
    Map<String, ObjectNode> sampleArgs() {
        Map<String, ObjectNode> args = new java.util.LinkedHashMap<>();
        args.put("symbol", args().put("query", "help"));
        args.put("definition", args().put("path", CONTROLLER).put("line", 5).put("col", 9));
        args.put("callers", symbolArgs(FAST_RUN));
        args.put("callees", symbolArgs(RUN));
        args.put("overrides", symbolArgs(RUN));
        args.put("paths_to_entry_points", symbolArgs(HELPER));
        args.put("call_graph_diff", args());
        args.put("compile_errors", args());
        args.put("tests_for", symbolArgs(HELPER));
        return args;
    }

    /** {@link CodeFacts} over the in-memory facts, with index states set per commit and every commit recorded. */
    static final class StateFacts implements CodeFacts {
        private final CodeFacts delegate;
        private final Map<CommitSha, Optional<IndexStatus.State>> states = new HashMap<>();
        final Set<CommitSha> seen = new LinkedHashSet<>();

        StateFacts(CodeFacts delegate) {
            this.delegate = delegate;
        }

        /** The commit's index is in the state, or missing when empty. */
        void state(CommitSha commit, Optional<IndexStatus.State> state) {
            states.put(commit, state);
        }

        private CommitSha see(CommitSha commit) {
            seen.add(commit);
            return commit;
        }

        @Override
        public Optional<IndexStatus> status(CommitSha commit) {
            see(commit);
            Optional<IndexStatus.State> state = states.get(commit);
            if (state == null) {
                return delegate.status(commit)
                        .map(s -> new IndexStatus(
                                commit,
                                s.state(),
                                s.files(),
                                0.873,
                                Map.of("com.google.", 12, "io.x.gen.", 40),
                                s.skippedUnits(),
                                s.run()));
            }
            return state.map(s -> new IndexStatus(commit, s, 0, 0, Map.of()));
        }

        @Override
        public Optional<SymbolFact> symbol(CommitSha commit, SymbolId id) {
            return delegate.symbol(see(commit), id);
        }

        @Override
        public Optional<SymbolId> symbolAt(CommitSha commit, RepoPath path, int line, int column) {
            return delegate.symbolAt(see(commit), path, line, column);
        }

        @Override
        public Optional<ReferenceFact> referenceAt(CommitSha commit, RepoPath path, int line, int column) {
            return delegate.referenceAt(see(commit), path, line, column);
        }

        @Override
        public List<ReferenceFact> referencesIn(CommitSha commit, RepoPath path) {
            return delegate.referencesIn(see(commit), path);
        }

        @Override
        public List<SymbolFact> symbolsIn(CommitSha commit, RepoPath path) {
            return delegate.symbolsIn(see(commit), path);
        }

        @Override
        public Stream<SymbolFact> symbols(CommitSha commit) {
            return delegate.symbols(see(commit));
        }

        @Override
        public Stream<ReferenceFact> references(CommitSha commit) {
            return delegate.references(see(commit));
        }

        @Override
        public List<SymbolFact> search(CommitSha commit, String query, int limit) {
            return delegate.search(see(commit), query, limit);
        }

        @Override
        public List<ReferenceFact> referencesTo(CommitSha commit, SymbolId id) {
            return delegate.referencesTo(see(commit), id);
        }

        @Override
        public List<ReferenceFact> referencesFrom(CommitSha commit, SymbolId id) {
            return delegate.referencesFrom(see(commit), id);
        }

        @Override
        public Set<SymbolId> overriddenBy(CommitSha commit, SymbolId id) {
            return delegate.overriddenBy(see(commit), id);
        }

        @Override
        public Set<SymbolId> overrides(CommitSha commit, SymbolId id) {
            return delegate.overrides(see(commit), id);
        }

        @Override
        public List<EntryPointFact> entryPoints(CommitSha commit) {
            return delegate.entryPoints(see(commit));
        }
    }

    /** A {@link CodeIntel} that records every commit it is asked about. */
    static final class RecordingIntel implements CodeIntel {
        private final CodeIntel delegate;
        final List<CommitSha> seen = new ArrayList<>();
        final List<Optional<SymbolId>> diffSymbols = new ArrayList<>();

        RecordingIntel(CodeIntel delegate) {
            this.delegate = delegate;
        }

        private CommitSha see(CommitSha commit) {
            seen.add(commit);
            return commit;
        }

        @Override
        public Optional<SymbolFact> definition(CommitSha commit, RepoPath path, int line, int column) {
            return delegate.definition(see(commit), path, line, column);
        }

        @Override
        public Optional<Hover> hover(CommitSha commit, RepoPath path, int line, int column) {
            return delegate.hover(see(commit), path, line, column);
        }

        @Override
        public ReferenceResult searchReferences(CommitSha commit, SymbolId symbol) {
            return delegate.searchReferences(see(commit), symbol);
        }

        @Override
        public CallerResult searchCallers(CommitSha commit, SymbolId symbol, int depth) {
            return delegate.searchCallers(see(commit), symbol, depth);
        }

        @Override
        public CalleeResult searchCallees(CommitSha commit, SymbolId symbol) {
            return delegate.searchCallees(see(commit), symbol);
        }

        @Override
        public OverrideResult searchOverrides(CommitSha commit, SymbolId symbol) {
            return delegate.searchOverrides(see(commit), symbol);
        }

        @Override
        public PathResult searchPaths(CommitSha commit, SymbolId symbol, int maxDepth) {
            return delegate.searchPaths(see(commit), symbol, maxDepth);
        }

        @Override
        public GraphDiff graphDiff(CommitSha base, CommitSha head, Optional<SymbolId> symbol) {
            see(base);
            see(head);
            diffSymbols.add(symbol);
            return delegate.graphDiff(base, head, symbol);
        }
    }
}
