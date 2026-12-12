package dev.joao.skeptic.workflows.explain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.rundir.ExplainDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.RunDirectories;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.PreflightGate;
import dev.joao.skeptic.ai.runner.PriceTable;
import dev.joao.skeptic.ai.runner.RunnerOptions;
import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.EdgeProvenance;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.StoryNode;
import dev.joao.skeptic.core.plan.StorySource;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RecordingJobEvents;
import dev.joao.skeptic.core.testing.StubCodeIntel;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.mcp.ask.AskTools;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.auth.TokenIssuers;
import dev.joao.skeptic.mcp.explain.ExplainSink;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.analyse.AnalysedPlan;
import dev.joao.skeptic.workflows.analyse.StoredPlans;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/**
 * Everything the explain handler runs against in the tests: the fixture repository of {@code make-repo.sh} (PR 101,
 * which adds {@code Calculator#subtract}), a SQLite database with the workflows, findings and jobs tables, a stored
 * plan with one story ({@code add} calling the changed {@code subtract}), the real explain directory builder, runner
 * and token issuer, fake-claude through {@code fixtures/workflows/claude} with the scenarios of
 * {@code fixtures/workflows/explain/scenarios}, and {@link ExplainMcpServer} routing their MCP calls by the job's
 * token.
 */
final class ExplainHarness implements AutoCloseable {
    static final PrNumber PR = PrNumber.of(101);
    static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    static final CommitSha REREVIEW = CommitSha.of("ce96b7f03c29b216d773e6622df1b399e736d7c8");
    static final String MODEL = "claude-opus-5-5";
    static final SymbolId ADD = SymbolId.of("io.example.core.Calculator#add(int,int)");
    static final SymbolId SUBTRACT = SymbolId.of("io.example.core.Calculator#subtract(int,int)");
    static final RepoPath CALCULATOR = RepoPath.of("src/main/java/io/example/core/Calculator.java");
    static final JobId PLAN_JOB = JobId.of("01JF5Q7A00000000000000PA01");

    private static @Nullable Path fixtureRepo;

    final Path temp;
    final MutableClock clock = new MutableClock(Instant.parse("2026-12-11T10:00:00Z"));
    final UlidGenerator ids = new UlidGenerator(clock, new Random(9));
    final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA, WorkflowsModule.SCHEMA, FindingsModule.SCHEMA);
    final RecordingJobEvents events = new RecordingJobEvents(clock);
    final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    /** The monotonic source the tokens' validity is measured on, the Mac's in the app. */
    final java.util.concurrent.atomic.AtomicReference<java.util.function.LongSupplier> monotonic =
            new java.util.concurrent.atomic.AtomicReference<>(System::nanoTime);

    final TokenIssuer tokens = TokenIssuers.inMemory(() -> monotonic.get().getAsLong());
    final ExplainSink sink = ExplainSink.inMemory();
    final Map<JobId, Job> jobs = new ConcurrentHashMap<>();
    final Map<String, String> env = new HashMap<>();
    final ProcessRunner processes = ProcessRunners.jdk();
    final InMemoryCodeFacts codeFacts = new InMemoryCodeFacts();
    final StoredPlans plans;
    final Explanations explanations;
    final Path repo;
    final GitObjects git;
    final DiffSource diffs;
    final AnchorService anchors;
    final FindingsModule.Store findings;
    final Path runBase;
    final Path argsLog;
    final ExplainMcpServer mcp;
    PreflightGate gate = Optional::empty;
    ExplainOverlay overlay = ExplainOverlay.none();
    Downtime downtime = Downtime.none();
    Duration maxDuration = ExplainSettings.DEFAULT_MAX_DURATION;
    BigDecimal budgetUsd = ExplainSettings.DEFAULT_BUDGET_USD;

    ExplainHarness(Path temp) throws IOException {
        this.temp = temp;
        this.repo = fixtureRepo();
        GitModule module = new GitModule(processes);
        this.git = module.objects(repo);
        this.diffs = module.diffs(repo, git);
        this.anchors = AnchorService.create(git, diffs, module.lines(repo));
        this.findings = FindingsModule.store(db.dataSource(), git, diffs, ids);
        this.plans = StoredPlans.sqlite(db.dataSource());
        this.explanations = Explanations.sqlite(db.dataSource());
        this.runBase = Files.createDirectories(temp.resolve("runs"));
        Files.createDirectories(temp.resolve("home"));
        this.argsLog = temp.resolve("claude-args.json");
        env.put("FAKE_CLAUDE_ARGS_LOG", argsLog.toString());
        this.mcp = new ExplainMcpServer(
                tokens,
                sink,
                new AskTools.Sources(
                        snapshots,
                        new InMemoryFactsStore(),
                        git,
                        diffs,
                        new StubCodeIntel(),
                        codeFacts,
                        Optional.empty()));
        codeFacts
                .at(HEAD)
                .symbol(method(ADD, "add", "public int add(int a, int b)", 4, 6))
                .symbol(method(SUBTRACT, "subtract", "public int subtract(int a, int b)", 8, 10));
        scenario("explain-submit");
        synced(HEAD);
        planned(HEAD, PLAN_JOB);
    }

    static SymbolFact method(SymbolId id, String name, String signature, int start, int end) {
        return new SymbolFact(
                id,
                SymbolKind.METHOD,
                name,
                signature,
                Optional.empty(),
                new SourceLocation(CALCULATOR, LineRange.of(start, end)),
                new NamePosition(start, 16, 16 + name.length()),
                Optional.of(SymbolId.of("io.example.core.Calculator")),
                Set.of("public"),
                List.of());
    }

    static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("settings.gradle.kts"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }

    /** {@code make-repo.sh}, once per test JVM. Tests only read it. */
    static synchronized Path fixtureRepo() throws IOException {
        Path existing = fixtureRepo;
        if (existing != null) {
            return existing;
        }
        String base = System.getProperty("skeptic.test-data", System.getProperty("java.io.tmpdir"));
        Path target = Path.of(base, "explain-repo-" + ProcessHandle.current().pid() + "-" + System.nanoTime());
        Files.createDirectories(target.getParent());
        var result = ProcessRunners.jdk()
                .run(ProcessSpec.of(
                                "bash",
                                repoRoot().resolve("fixtures/git/make-repo.sh").toString(),
                                target.toString())
                        .timeout(Duration.ofMinutes(2))
                        .build());
        assertThat(result.succeeded()).as(result.stderrText()).isTrue();
        fixtureRepo = target;
        return target;
    }

    static Path scenarioPath(String name) {
        return repoRoot().resolve("fixtures/workflows/explain/scenarios").resolve(name);
    }

    void scenario(String name) {
        env.put("FAKE_CLAUDE_SCENARIO", scenarioPath(name).toString());
    }

    /** A scenario a test wrote, in a directory of its own. */
    void scenario(Path dir) {
        env.put("FAKE_CLAUDE_SCENARIO", dir.toString());
    }

    /** Saves a snapshot of PR 101 at {@code head}, as a sync would. */
    void synced(CommitSha head) {
        PrContext context = new PrContext(
                PR,
                "Add subtract",
                "test-author",
                "",
                "open",
                "master",
                MERGE_BASE,
                List.of(),
                List.of(),
                List.of(),
                List.of());
        snapshots.save(new PrSnapshot(
                PR,
                "Add subtract",
                "test-author",
                "https://github.com/example/repo/pull/101",
                "master",
                head,
                MERGE_BASE,
                MERGE_BASE,
                clock.instant(),
                context));
        clock.advance(Duration.ofSeconds(1));
    }

    /** The story: {@code add}, unchanged, calling {@code subtract}, which the PR added. */
    static Story story() {
        return new Story(
                "S1",
                1,
                Story.Kind.CROSS_CUTTING,
                "Calculator add",
                Optional.empty(),
                Optional.empty(),
                StorySource.INDEX,
                List.of(SUBTRACT),
                List.of("U1"),
                0.7,
                List.of(
                        new StoryNode(
                                0,
                                OptionalInt.empty(),
                                StoryNode.Kind.CROSS_CUTTING,
                                Optional.of(ADD),
                                "Calculator#add",
                                false,
                                List.of(),
                                Optional.empty(),
                                Optional.empty(),
                                Optional.empty(),
                                List.of(),
                                OptionalInt.empty(),
                                false),
                        new StoryNode(
                                1,
                                OptionalInt.of(0),
                                StoryNode.Kind.CALL,
                                Optional.of(SUBTRACT),
                                "Calculator#subtract",
                                true,
                                List.of("body"),
                                Optional.of("U1"),
                                Optional.of(EdgeProvenance.RESOLVED),
                                Optional.empty(),
                                List.of(),
                                OptionalInt.empty(),
                                false)),
                List.of(),
                true,
                List.of());
    }

    /** Stores the analyse job's plan of {@code head}, with {@link #story()}. */
    void planned(CommitSha head, JobId job) {
        Plan plan = new Plan(
                PR,
                head,
                List.of(new ReviewUnit(
                        "U1", 1, 0.7, "Calculator", List.of(SUBTRACT), List.of(CALCULATOR), List.of(), "{}")),
                List.of(),
                List.of(),
                List.of(story()),
                List.of());
        plans.save(new AnalysedPlan(
                plan, MERGE_BASE, IndexAvailability.READY, IndexAvailability.READY, job, clock.instant(), Set.of()));
    }

    /** The user's request, as {@code POST /api/prs/101/explain} writes it. */
    String requested() {
        String id = ids.next();
        explanations.request(new Explanations.Request(
                id, PR, HEAD, MERGE_BASE, PLAN_JOB, MODEL, ExplainSettings.DEFAULT_EFFORT, clock.instant()));
        return id;
    }

    /** An {@code EXPLAIN} job of PR 101 whose row carries {@code params}. */
    JobId job(String params) {
        JobId id = JobId.of(ids.next());
        jobs.put(
                id,
                new Job(
                        id,
                        JobType.EXPLAIN,
                        OptionalInt.of(PR.value()),
                        Optional.of(HEAD.hex()),
                        params,
                        "hash",
                        JobStatus.RUNNING,
                        JobPriority.USER,
                        1,
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        Optional.empty(),
                        OptionalInt.empty(),
                        OptionalInt.empty(),
                        OptionalInt.empty(),
                        clock.instant(),
                        Optional.of(clock.instant()),
                        Optional.empty(),
                        Optional.empty()));
        return id;
    }

    /** A request and its job. */
    JobId requestedJob() {
        return boundJob(requested());
    }

    /** A job naming {@code request}, bound to it as the API binds it when it queues the job. */
    JobId boundJob(String request) {
        JobId job = job(new ExplainParams(request).toJson());
        explanations.queued(request, job);
        return job;
    }

    List<String> expectedMcpTools() throws IOException {
        try (InputStream tools = Files.newInputStream(repoRoot().resolve("contracts/mcp-tools.json"))) {
            List<String> expected = new java.util.ArrayList<>(RunDirectories.explainMcpTools(tools));
            if (mcp.graphNotes.isPresent()) {
                expected.add("mcp__skeptic__" + dev.joao.skeptic.mcp.graphnote.GraphNoteTools.TOOL);
            }
            return List.copyOf(expected);
        }
    }

    ExplainSettings settings() throws IOException {
        return new ExplainSettings(
                runBase,
                mcp.url(),
                MODEL,
                ExplainSettings.DEFAULT_EFFORT,
                Set.of(MODEL),
                budgetUsd,
                maxDuration,
                expectedMcpTools());
    }

    ClaudeRunner runner() {
        ClaudeSettings settings = new ClaudeSettings(
                repoRoot().resolve("fixtures/workflows/claude"),
                temp.resolve("home"),
                "test-project",
                "global",
                Map.copyOf(env));
        RunnerOptions options = new RunnerOptions(
                Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofMinutes(2), PriceTable.defaults());
        return new ClaudeRunner(processes, clock, settings, Optional::empty, options);
    }

    ExplainDirectoryBuilder directories() throws IOException {
        Path root = repoRoot();
        try (InputStream schema = Files.newInputStream(root.resolve("contracts/claude-settings.schema.json"));
                InputStream tools = Files.newInputStream(root.resolve("contracts/mcp-tools.json"))) {
            return RunDirectories.explainBuilder(schema, tools, "");
        }
    }

    ExplainHandler handler() throws IOException {
        return new ExplainHandler(
                settings(),
                new ExplainHandler.Ports(
                        id -> Optional.ofNullable(jobs.get(id)),
                        snapshots,
                        plans,
                        diffs,
                        codeFacts,
                        findings.query(),
                        anchors,
                        ExplainHints.sqlite(db.dataSource()),
                        overlay,
                        sink,
                        directories(),
                        runner(),
                        () -> gate.refusal(),
                        tokens,
                        events,
                        downtime,
                        db.dataSource(),
                        clock));
    }

    ExplainOutcome run(JobId job, TestExplainContext context) throws Exception {
        return handler().explain(job, jobs.get(job).params(), context);
    }

    Path runDir(JobId job) {
        return runBase.resolve(job.value());
    }

    /** The argv of the last {@code claude} call, empty when none ran. */
    Optional<String> args() throws IOException {
        return Files.exists(argsLog) ? Optional.of(Files.readString(argsLog)) : Optional.empty();
    }

    @Override
    public void close() {
        mcp.close();
        db.close();
    }
}
