package dev.joao.skeptic.workflows.review;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.rundir.RunDirectories;
import dev.joao.skeptic.ai.rundir.RunDirectoryBuilder;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.PreflightGate;
import dev.joao.skeptic.ai.runner.PriceTable;
import dev.joao.skeptic.ai.runner.RunnerOptions;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RecordingJobEvents;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.mcp.auth.BearerToken;
import dev.joao.skeptic.mcp.auth.TokenIssuer;
import dev.joao.skeptic.mcp.auth.TokenIssuers;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.ObjectMapper;

/**
 * Everything the review handler runs against in the tests: the fixture repository of {@code make-repo.sh} (PR 101 at
 * its real head and merge-base, which the fake review files name), a SQLite database with the workflows and findings
 * tables, the real run directory builder, runner, lint adapter, merger, promoter and token issuer, and fake-claude
 * through {@code fixtures/workflows/claude}.
 */
final class ReviewHarness implements AutoCloseable {
    static final PrNumber PR = PrNumber.of(101);
    static final CommitSha HEAD = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    static final CommitSha MERGE_BASE = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    static final CommitSha BASE_TIP = CommitSha.of("b04ea6a28ba89f2fe0147a74bcb191cce921827b");
    /** {@code pr101.rereview}: a real commit of the fixture repo that the fake review files don't name. */
    static final CommitSha REREVIEW = CommitSha.of("ce96b7f03c29b216d773e6622df1b399e736d7c8");
    /** {@code master.1}: a real commit that is not PR 101's merge-base. */
    static final CommitSha OTHER_BASE = CommitSha.of("4cba60d52f22e86eb123873729d396cec28fdd16");

    static final String REVIEW_NAME = "NO-ISSUE_pr_101_review.md";
    static final String MODEL = "claude-opus-5-5";
    static final String SKILL_VERSION = "2026-09-09";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static @Nullable Path fixtureRepo;

    final Path temp;
    final MutableClock clock = new MutableClock(Instant.parse("2026-12-07T10:00:00Z"));
    final UlidGenerator ids = new UlidGenerator(clock);
    final TestDatabase db = TestDatabase.create(WorkflowsModule.SCHEMA, FindingsModule.SCHEMA);
    final RecordingJobEvents events = new RecordingJobEvents(clock);
    final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    final InMemoryFactsStore facts = new InMemoryFactsStore();
    final RecordingTokens tokens = new RecordingTokens(TokenIssuers.inMemory(clock));
    final Map<JobId, Job> jobs = new ConcurrentHashMap<>();
    final Map<String, String> env = new HashMap<>();
    final ProcessRunner processes = ProcessRunners.jdk();
    final GitObjects git;
    final DiffSource diffs;
    final FindingsModule.Store findings;
    final ReviewSubmissions submissions;
    final ReviewRuns runs;
    final Path reviewsDir;
    final Path runBase;
    final Path replayDir;
    final Path callsLog;
    PreflightGate gate = Optional::empty;

    ReviewHarness(Path temp) throws IOException {
        this.temp = temp;
        Path repo = fixtureRepo();
        GitModule module = new GitModule(processes);
        this.git = module.objects(repo);
        this.diffs = module.diffs(repo);
        this.findings = FindingsModule.store(db.dataSource(), git, diffs, ids);
        this.submissions = ReviewSubmissions.recording(findings.submissions(), db::dataSource);
        this.runs = ReviewRuns.sqlite(db.dataSource());
        this.reviewsDir = Files.createDirectories(temp.resolve("pr-analysis"));
        this.runBase = Files.createDirectories(temp.resolve("runs"));
        this.replayDir = Files.createDirectories(temp.resolve("sync-run/control/replay"));
        Files.writeString(replayDir.resolve("gh.jsonl"), "");
        Files.createDirectories(temp.resolve("home"));
        this.callsLog = temp.resolve("claude-calls.jsonl");
        env.put("FAKE_CLAUDE_CALLS", callsLog.toString());
        scenario("success");
        synced(HEAD, MERGE_BASE);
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

    /** {@code make-repo.sh}, once per test JVM. Tests only read it and clone it with {@code --shared}. */
    static synchronized Path fixtureRepo() throws IOException {
        Path existing = fixtureRepo;
        if (existing != null) {
            return existing;
        }
        {
            String base = System.getProperty("skeptic.test-data", System.getProperty("java.io.tmpdir"));
            Path target = Path.of(base, "review-repo-" + ProcessHandle.current().pid() + "-" + System.nanoTime());
            Files.createDirectories(target.getParent());
            var result = ProcessRunners.jdk()
                    .run(dev.joao.skeptic.core.process.ProcessSpec.of(
                                    "bash",
                                    repoRoot()
                                            .resolve("fixtures/git/make-repo.sh")
                                            .toString(),
                                    target.toString())
                            .timeout(Duration.ofMinutes(2))
                            .build());
            assertThat(result.succeeded()).as(result.stderrText()).isTrue();
            fixtureRepo = target;
            return target;
        }
    }

    /** A shared fake-claude scenario, or one of {@code fixtures/workflows/scenarios}. */
    static Path scenarioPath(String name) {
        Path own = repoRoot().resolve("fixtures/workflows/scenarios").resolve(name);
        return Files.isDirectory(own)
                ? own
                : repoRoot().resolve("fixtures/fake-claude/scenarios").resolve(name);
    }

    void scenario(String name) {
        env.put("FAKE_CLAUDE_SCENARIO", scenarioPath(name).toString());
    }

    void resumeScenario(String name) {
        env.put("FAKE_CLAUDE_RESUME_SCENARIO", scenarioPath(name).toString());
    }

    /** Saves a snapshot and a facts pack for PR 101 at {@code head}, as a sync would. */
    void synced(CommitSha head, CommitSha mergeBase) {
        PrContext context = new PrContext(
                PR,
                "Add build script",
                "test-author",
                "",
                "open",
                "master",
                mergeBase,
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
                mergeBase,
                BASE_TIP,
                clock.instant(),
                context));
        facts.save(new FactsPack(PR, head, mergeBase, clock.instant(), List.of()));
    }

    JobId job(Optional<CommitSha> head) {
        JobId id = JobId.of(ids.next());
        jobs.put(
                id,
                new Job(
                        id,
                        JobType.REVIEW,
                        OptionalInt.of(PR.value()),
                        Optional.of(head.map(CommitSha::hex).orElse("")),
                        "{}",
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

    JobId job() {
        return job(Optional.of(HEAD));
    }

    ReviewSettings settings() {
        return new ReviewSettings(
                runBase,
                repoRoot().resolve("fixtures/workflows/skill"),
                reviewsDir,
                fixtureRepoUnchecked(),
                "https://github.com/example/repo",
                "http://127.0.0.1:7779/mcp",
                MODEL,
                "high",
                ReviewSettings.DEFAULT_TYPE_BUDGET,
                Duration.ofHours(3),
                Set.of("core"),
                List.of("mcp__skeptic__submit_finding"));
    }

    private static Path fixtureRepoUnchecked() {
        try {
            return fixtureRepo();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    ClaudeRunner runner() {
        ClaudeSettings settings = new ClaudeSettings(
                repoRoot().resolve("fixtures/workflows/claude"),
                temp.resolve("home"),
                "test-project",
                "global",
                Map.copyOf(env));
        RunnerOptions options = new RunnerOptions(
                Duration.ofSeconds(5),
                Duration.ofSeconds(10),
                Duration.ofMillis(250),
                Duration.ofMinutes(2),
                PriceTable.defaults());
        return new ClaudeRunner(processes, clock, settings, Optional::empty, options);
    }

    RunDirectoryBuilder runDirectories() throws IOException {
        Path root = repoRoot();
        try (InputStream schema = Files.newInputStream(root.resolve("contracts/claude-settings.schema.json"));
                InputStream tools = Files.newInputStream(root.resolve("contracts/mcp-tools.json"))) {
            return RunDirectories.builder(schema, tools, "");
        }
    }

    /** A handler over the current scenario and gate. */
    ReviewHandler handler() throws IOException {
        return handler(
                id -> Optional.ofNullable(jobs.get(id)),
                (pr, head) -> pr.equals(PR) ? Optional.of(replayDir) : Optional.empty());
    }

    /** A handler that finds jobs and sync recordings through {@code lookup} and {@code replays}. */
    ReviewHandler handler(JobLookup lookup, ReplaySource replays) throws IOException {
        return new ReviewHandler(
                settings(),
                new ReviewHandler.Ports(
                        lookup,
                        snapshots,
                        facts,
                        git,
                        replays,
                        runDirectories(),
                        runner(),
                        () -> gate.refusal(),
                        tokens,
                        new ReviewLint(repoRoot().resolve("fixtures/workflows/skill"), processes),
                        FindingsModule.merger(db.dataSource(), ids),
                        FindingsModule.promoter(),
                        events,
                        processes,
                        db.dataSource(),
                        clock));
    }

    Path runDir(JobId job) {
        return runBase.resolve(job.value());
    }

    Path target() {
        return reviewsDir.resolve(REVIEW_NAME);
    }

    static byte[] scenarioReview(String scenario) throws IOException {
        return Files.readAllBytes(scenarioPath(scenario).resolve("review.md"));
    }

    /** The bearer token written to the job's {@code control/mcp.json}. */
    BearerToken tokenOf(JobId job) throws IOException {
        String json = Files.readString(runDir(job).resolve("control/mcp.json"), StandardCharsets.UTF_8);
        String header = JSON.readTree(json)
                .get("mcpServers")
                .get("skeptic")
                .get("headers")
                .get("Authorization")
                .asString();
        assertThat(header).startsWith("Bearer ");
        return new BearerToken(header.substring("Bearer ".length()));
    }

    /** Each claude call's argv, oldest first. */
    List<List<String>> calls() throws IOException {
        List<List<String>> out = new ArrayList<>();
        if (!Files.exists(callsLog)) {
            return out;
        }
        for (String line : Files.readAllLines(callsLog)) {
            List<String> argv = new ArrayList<>();
            JSON.readTree(line).forEach(n -> argv.add(n.asString()));
            out.add(argv);
        }
        return out;
    }

    static Optional<String> flag(List<String> argv, String flag) {
        int i = argv.indexOf(flag);
        return i < 0 || i + 1 >= argv.size() ? Optional.empty() : Optional.of(argv.get(i + 1));
    }

    /**
     * The PR's rows in the findings module's {@code finding} table as {@code "<file id> <origin> <title>"}.
     * {@code FindingQuery.findings} can't read merged rows yet (FIN-1 writes {@code MergeOrigin} names and a null
     * {@code introduced}, which its own reader rejects), so the test reads the table.
     */
    List<String> findingRows() {
        return db.jdbc()
                .sql("SELECT file_id, origin, title FROM finding WHERE pr_number = ? ORDER BY file_id")
                .param(PR.value())
                .query((rs, row) ->
                        rs.getString("file_id") + " " + rs.getString("origin") + " " + rs.getString("title"))
                .list();
    }

    /** Anchors stored for the PR's finding {@code fileId}, as {@code "<side> <path>:<start>-<end> <role>"}. */
    List<String> anchorRows(String fileId) {
        return db.jdbc()
                .sql("""
                        SELECT a.side, a.path, a.line_start, a.line_end, a.role FROM finding_anchor a
                        JOIN finding f ON f.key = a.finding_key WHERE f.pr_number = ? AND f.file_id = ?
                        ORDER BY a.position
                        """)
                .param(PR.value())
                .param(fileId)
                .query((rs, row) -> rs.getString("side") + " " + rs.getString("path") + ":" + rs.getInt("line_start")
                        + "-" + rs.getInt("line_end") + " " + rs.getString("role"))
                .list();
    }

    List<String> eventTypes(JobId job) {
        return events.types(job);
    }

    /** Waits for a condition, failing after {@code timeout}. */
    static void await(String what, Duration timeout, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out waiting for " + what);
            }
            Thread.sleep(20);
        }
    }

    @Override
    public void close() {
        db.close();
    }

    /** The in-memory issuer, recording what was issued and revoked. */
    static final class RecordingTokens implements TokenIssuer {
        record Issued(ReviewScope scope, Duration validity, BearerToken token) {}

        private final TokenIssuer delegate;
        final List<Issued> issued = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<BearerToken> revoked = new java.util.concurrent.CopyOnWriteArrayList<>();

        RecordingTokens(TokenIssuer delegate) {
            this.delegate = delegate;
        }

        @Override
        public BearerToken issue(ReviewScope scope, Duration validity) {
            BearerToken token = delegate.issue(scope, validity);
            issued.add(new Issued(scope, validity, token));
            return token;
        }

        @Override
        public Optional<ReviewScope> validate(BearerToken token) {
            return delegate.validate(token);
        }

        @Override
        public void revoke(BearerToken token) {
            revoked.add(token);
            delegate.revoke(token);
        }

        @Override
        public void revokeAll(ReviewScope scope) {
            delegate.revokeAll(scope);
        }
    }

    static BigDecimal usd(String value) {
        return new BigDecimal(value);
    }
}
