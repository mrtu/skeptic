package dev.joao.skeptic.workflows.ask;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.rundir.AskDirectoryBuilder;
import dev.joao.skeptic.ai.rundir.RunDirectories;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.PreflightGate;
import dev.joao.skeptic.ai.runner.PriceTable;
import dev.joao.skeptic.ai.runner.RunnerOptions;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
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
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvents;
import dev.joao.skeptic.findings.thread.Author;
import dev.joao.skeptic.findings.thread.PostOutcome;
import dev.joao.skeptic.findings.thread.ThreadMessage;
import dev.joao.skeptic.findings.thread.Threads;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.mcp.ask.AskTools;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.auth.TokenIssuers;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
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
 * Everything the ask handler runs against in the tests: the fixture repository of {@code make-repo.sh} (PR 101 at its
 * real head and merge-base), a SQLite database with the workflows, findings and jobs tables, the findings store's real
 * threads, sink, history and anchors, the real ask directory builder, runner and token issuer, fake-claude through
 * {@code fixtures/workflows/claude}, and {@link AskMcpServer} routing the scenarios' MCP calls to the real sink by the
 * job's token. The PR's review file is fake-claude's {@code success} one, merged as a review would, so its finding
 * {@code 101-W1} has its anchors and its stored text.
 */
final class AskHarness implements AutoCloseable {
    static final PrNumber PR = PrNumber.of(101);
    static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    /** {@code pr101.rereview}: PR 101 and one more commit, a head newer than the one the finding was raised at. */
    static final CommitSha REREVIEW = CommitSha.of("ce96b7f03c29b216d773e6622df1b399e736d7c8");

    static final String REVIEW_NAME = "NO-ISSUE_pr_101_review.md";
    static final String MODEL = "claude-opus-5-5";
    static final String USER = "reviewer";

    private static @Nullable Path fixtureRepo;

    final Path temp;
    final MutableClock clock = new MutableClock(Instant.parse("2026-12-11T10:00:00Z"));
    final UlidGenerator ids = new UlidGenerator(clock, new Random(4));
    final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA, WorkflowsModule.SCHEMA, FindingsModule.SCHEMA);
    final RecordingJobEvents events = new RecordingJobEvents(clock);
    final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    final RecordingTokens tokens = new RecordingTokens(TokenIssuers.inMemory());
    final Map<JobId, Job> jobs = new ConcurrentHashMap<>();
    final Map<String, String> env = new HashMap<>();
    final ProcessRunner processes = ProcessRunners.jdk();
    final Path repo;
    final GitObjects git;
    final DiffSource diffs;
    final AnchorService anchors;
    final FindingsModule.Store findings;
    final PendingEdits edits;
    final Threads threads;
    final AskSink sink;
    final FindingEvents history;
    final Path reviewsDir;
    final Path runBase;
    final Path callsLog;
    final AskMcpServer mcp;
    PreflightGate gate = Optional::empty;
    /** Where the handler finds its job's row: the test's map, or a real queue. */
    dev.joao.skeptic.workflows.review.JobLookup lookup = id -> Optional.ofNullable(jobs.get(id));

    Downtime downtime = Downtime.none();
    Duration maxDuration = AskSettings.DEFAULT_MAX_DURATION;
    BigDecimal budgetUsd = AskSettings.DEFAULT_BUDGET_USD;
    /** What a review running on the PR head is reserved. */
    BigDecimal reviewGrant = dev.joao.skeptic.workflows.review.ReviewSettings.DEFAULT_TYPE_BUDGET;

    AskHarness(Path temp) throws IOException {
        this.temp = temp;
        this.repo = fixtureRepo();
        GitModule module = new GitModule(processes);
        this.git = module.objects(repo);
        this.diffs = module.diffs(repo, git);
        this.anchors = AnchorService.create(git, diffs, module.lines(repo));
        this.findings = FindingsModule.store(db.dataSource(), git, diffs, ids);
        this.edits = FindingsModule.pendingEdits(db.dataSource(), git, ids, clock);
        this.threads = FindingsModule.threads(db.dataSource(), ids, clock);
        this.sink = FindingsModule.askSink(db.dataSource(), edits, ids, clock);
        this.history = FindingsModule.events(db.dataSource(), ids);
        this.reviewsDir = Files.createDirectories(temp.resolve("pr-analysis"));
        this.runBase = Files.createDirectories(temp.resolve("runs"));
        Files.createDirectories(temp.resolve("home"));
        this.callsLog = temp.resolve("claude-calls.jsonl");
        env.put("FAKE_CLAUDE_CALLS", callsLog.toString());
        this.mcp = new AskMcpServer(
                tokens,
                sink,
                new AskTools.Sources(
                        snapshots,
                        new InMemoryFactsStore(),
                        git,
                        diffs,
                        new StubCodeIntel(),
                        new InMemoryCodeFacts(),
                        Optional.empty()));
        scenario("ask-reply");
        synced(HEAD);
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
        Path target = Path.of(base, "ask-repo-" + ProcessHandle.current().pid() + "-" + System.nanoTime());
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

    /** A scenario of {@code fixtures/workflows/scenarios}, or a shared fake-claude one. */
    static Path scenarioPath(String name) {
        Path own = repoRoot().resolve("fixtures/workflows/scenarios").resolve(name);
        return Files.isDirectory(own)
                ? own
                : repoRoot().resolve("fixtures/fake-claude/scenarios").resolve(name);
    }

    void scenario(String name) {
        env.put("FAKE_CLAUDE_SCENARIO", scenarioPath(name).toString());
    }

    /** Saves a snapshot of PR 101 at {@code head}, as a sync would. */
    void synced(CommitSha head) {
        PrContext context = new PrContext(
                PR,
                "Add build script",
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
                "Add build script",
                "test-author",
                "https://github.com/example/repo/pull/101",
                "master",
                head,
                MERGE_BASE,
                MERGE_BASE,
                clock.instant(),
                context));
    }

    /**
     * Writes fake-claude's {@code success} review file into the reviews directory and merges it as review {@code job}
     * would, so the PR has the file finding {@code 101-W1} with anchors at {@link #HEAD} and its stored text.
     *
     * @return the finding's key
     */
    FindingKey reviewed() throws IOException {
        byte[] bytes = Files.readAllBytes(scenarioPath("success").resolve("review.md"));
        Files.write(reviewsDir.resolve(REVIEW_NAME), bytes);
        ReviewFileView view =
                ReviewFileParser.create().parse(bytes).file().orElseThrow().buildView();
        FindingMerger merger = FindingsModule.merger(db.dataSource(), ids, anchors);
        JobId review = JobId.of(ids.next());
        merger.mergeAndPersist(PR, view, review, Actor.reviewJob(review), EventOperation.MERGED);
        return findings.query().findings(PR).getFirst().key();
    }

    /** Posts the user's message, as the API does for "Send". */
    String userMessage(FindingKey finding, String text, Optional<String> context) {
        PostOutcome posted = threads.post(
                finding, Author.user(USER), text, context, Optional.empty(), Optional.of(HEAD), Optional.empty());
        return ((PostOutcome.Posted) posted).message().id();
    }

    List<ThreadMessage> thread(FindingKey finding) {
        return threads.of(finding);
    }

    /** An {@code ASK} job of PR 101 whose row pins {@code head} and carries {@code params}. */
    JobId job(Optional<CommitSha> head, String params) {
        JobId id = JobId.of(ids.next());
        jobs.put(
                id,
                new Job(
                        id,
                        JobType.ASK,
                        OptionalInt.of(PR.value()),
                        Optional.of(head.map(CommitSha::hex).orElse("")),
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

    JobId job(FindingKey finding, String message) {
        return job(Optional.of(HEAD), new AskParams(finding, message).toJson());
    }

    List<String> expectedMcpTools() throws IOException {
        try (InputStream tools = Files.newInputStream(repoRoot().resolve("contracts/mcp-tools.json"))) {
            return RunDirectories.askMcpTools(tools);
        }
    }

    AskSettings settings() throws IOException {
        return new AskSettings(
                runBase,
                reviewsDir,
                mcp.url(),
                MODEL,
                AskSettings.DEFAULT_EFFORT,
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

    AskDirectoryBuilder directories() throws IOException {
        Path root = repoRoot();
        try (InputStream schema = Files.newInputStream(root.resolve("contracts/claude-settings.schema.json"));
                InputStream tools = Files.newInputStream(root.resolve("contracts/mcp-tools.json"))) {
            return RunDirectories.askBuilder(schema, tools, "");
        }
    }

    AskHandler handler() throws IOException {
        return handler(runner());
    }

    AskHandler handler(ClaudeRunner runner) throws IOException {
        return new AskHandler(
                settings(),
                new AskHandler.Ports(
                        lookup,
                        snapshots,
                        git,
                        findings.query(),
                        edits,
                        history,
                        anchors,
                        threads,
                        sink,
                        directories(),
                        runner,
                        () -> gate.refusal(),
                        tokens,
                        events,
                        downtime,
                        db.dataSource(),
                        clock),
                reviewGrant);
    }

    Path runDir(JobId job) {
        return runBase.resolve(job.value());
    }

    /** The argv of each {@code claude} call, one JSON array per line. */
    List<String> calls() throws IOException {
        return Files.exists(callsLog) ? Files.readAllLines(callsLog) : List.of();
    }

    AskRuns runs() {
        return AskRuns.sqlite(db.dataSource());
    }

    /** Facts are not read by an ask: kept for the read tools' sources only. */
    static FactsPack noFacts() {
        return new FactsPack(PR, HEAD, MERGE_BASE, Instant.EPOCH, List.of());
    }

    @Override
    public void close() {
        mcp.close();
        db.close();
    }

    /** The in-memory issuer, recording how long each ask token was issued for. */
    static final class RecordingTokens implements TokenIssuer {
        private final TokenIssuer delegate;
        final List<Duration> askValidities = new java.util.concurrent.CopyOnWriteArrayList<>();

        RecordingTokens(TokenIssuer delegate) {
            this.delegate = delegate;
        }

        @Override
        public dev.joao.skeptic.mcp.auth.BearerToken issue(
                dev.joao.skeptic.core.finding.ReviewScope scope, Duration validity) {
            return delegate.issue(scope, validity);
        }

        @Override
        public Optional<dev.joao.skeptic.core.finding.ReviewScope> validate(
                dev.joao.skeptic.mcp.auth.BearerToken token) {
            return delegate.validate(token);
        }

        @Override
        public void revoke(dev.joao.skeptic.mcp.auth.BearerToken token) {
            delegate.revoke(token);
        }

        @Override
        public void revokeAll(dev.joao.skeptic.core.finding.ReviewScope scope) {
            delegate.revokeAll(scope);
        }

        @Override
        public dev.joao.skeptic.mcp.auth.BearerToken issueAsk(
                dev.joao.skeptic.core.finding.AskScope scope, Duration validity) {
            askValidities.add(validity);
            return delegate.issueAsk(scope, validity);
        }

        @Override
        public Optional<dev.joao.skeptic.core.finding.AskScope> validateAsk(
                dev.joao.skeptic.mcp.auth.BearerToken token) {
            return delegate.validateAsk(token);
        }

        @Override
        public Optional<dev.joao.skeptic.mcp.auth.TokenScope> resolve(dev.joao.skeptic.mcp.auth.BearerToken token) {
            return delegate.resolve(token);
        }

        @Override
        public void revokeAsk(dev.joao.skeptic.core.finding.AskScope scope) {
            delegate.revokeAsk(scope);
        }
    }
}
