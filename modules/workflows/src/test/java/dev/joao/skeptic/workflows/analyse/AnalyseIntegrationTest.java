package dev.joao.skeptic.workflows.analyse;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.graph.GraphCodeIntel;
import dev.joao.skeptic.graph.GraphLimits;
import dev.joao.skeptic.index.IndexModule;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.index.IndexerConfig;
import dev.joao.skeptic.index.SqliteCodeFacts;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.facts.FactsStores;
import dev.joao.skeptic.workflows.index.IndexHandler;
import dev.joao.skeptic.workflows.index.IndexPruner;
import dev.joao.skeptic.workflows.index.IndexScheduler;
import dev.joao.skeptic.workflows.index.IndexSettings;
import dev.joao.skeptic.workflows.internal.analyse.AnalyseJson;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import dev.joao.skeptic.workflows.sync.SyncHandler;
import dev.joao.skeptic.workflows.sync.SyncSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The analyse job end to end on {@code fixtures/minispring} committed into a temporary repository
 * ({@code fixtures/workflows/analyse/make-repo.sh}): the real sync handler, the real queue, the index scheduler with
 * its analyse hook, the index handler and the analyse handler over {@code index.db}. A sync of PR 102 indexes its head
 * and merge-base, the last index to land enqueues the analyse, and the plan has units in risk order reaching IDX-2's
 * REST entry point, with the tier 4 facts in {@code facts.json}. No network, {@code gh} or netspring.
 */
class AnalyseIntegrationTest {
    private static final PrNumber PR = PrNumber.of(102);
    private static final SymbolId SUBTRACT = SymbolId.of("io.example.polymon.overloads.Calculator#subtract(int,int)");
    private static final SymbolId UPDATE = SymbolId.of(
            "io.example.polymon.rest.ExperimentController#updateExperiment(long,io.example.polymon.model.ExperimentCompilable)");

    @TempDir
    Path temp;

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-11T10:00:00Z"));
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(11));
    private final ProcessRunner runner = ProcessRunners.jdk();
    private final TestDatabase indexDb = TestDatabase.create(IndexModule.SCHEMA);
    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA, WorkflowsModule.SCHEMA);
    private final JobEventStream events = JobsModule.events(db.dataSource(), clock);
    private final PrSnapshots snapshots = WorkflowsModule.prSnapshots(db.dataSource());
    private final FactsStore facts = FactsStores.sqlite(db.dataSource());
    private final IndexStore store = new IndexStore(indexDb.dataSource());
    private JobQueue queue;
    private IndexScheduler scheduler;
    private Path main;
    private Path runs;
    private JsonNode manifest;

    @BeforeEach
    void setUp() throws IOException {
        Path origin = temp.resolve("origin");
        exec(temp, "bash", fixtures().resolve("workflows/analyse/make-repo.sh").toString(), origin.toString());
        manifest = new ObjectMapper().readTree(Files.readString(origin.resolve(".git/manifest.json")));
        main = temp.resolve("main");
        exec(temp, "git", "clone", "-q", origin.toString(), main.toString());
        runs = temp.resolve("runs");
        queue = JobsModule.queue(db.dataSource(), clock, ids, events, JobsModule.costLedger(db.dataSource()));
    }

    @AfterEach
    void tearDown() {
        if (scheduler != null) {
            scheduler.close();
        }
        queue.close();
        db.close();
        indexDb.close();
    }

    @Test
    void aSyncIndexesBothSidesAndTheLastIndexAnalysesThePrIntoAPlanAndTheTier4Facts() throws Exception {
        start(indexHandler());

        Job sync = queue.enqueue(new EnqueueRequest(
                JobType.SYNC,
                OptionalInt.of(PR.value()),
                "",
                SyncParams.serialise(new SyncParams(PR, null, null, "master", List.of())),
                JobPriority.USER));

        await(
                "the analyse to end",
                () -> jobs(JobType.ANALYSE).stream().anyMatch(j -> j.status().isTerminal()));
        assertThat(queue.findById(sync.id()).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(jobs(JobType.INDEX))
                .hasSize(2)
                .allSatisfy(j -> assertThat(j.status()).isEqualTo(JobStatus.SUCCEEDED));
        Job job = jobs(JobType.ANALYSE).getFirst();
        assertThat(jobs(JobType.ANALYSE)).hasSize(1);
        assertThat(job.status()).as("%s", job.error()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(job.prNumber()).hasValue(PR.value());
        CommitSha head = sha("pr102.head");
        CommitSha base = sha("base");
        assertThat(job.headSha()).contains(head.hex());
        assertThat(queue.stages(job.id())).extracting(s -> s.stage()).containsExactlyElementsOf(AnalyseHandler.STAGES);

        // The plan: units in risk order, the REST handler and the method it now calls, with IDX-2's entry point
        AnalysedPlan analysed =
                StoredPlans.sqlite(db.dataSource()).analysed(PR, head).orElseThrow();
        assertThat(analysed.indexAvailable()).isTrue();
        assertThat(analysed.mergeBase()).isEqualTo(base);
        Plan plan = analysed.plan();
        assertThat(plan.units()).extracting(ReviewUnit::risk).isSortedAccordingTo((a, b) -> Double.compare(b, a));
        assertThat(plan.units()).extracting(ReviewUnit::id).first().isEqualTo("U1");
        assertThat(plan.units()).flatExtracting(ReviewUnit::symbols).contains(SUBTRACT, UPDATE);
        ReviewUnit subtract = plan.units().stream()
                .filter(u -> u.symbols().contains(SUBTRACT))
                .findFirst()
                .orElseThrow();
        JsonNode bundle = AnalyseJson.mapper().readTree(subtract.bundleJson());
        assertThat(bundle.get("entryPoints").toString()).contains("POST /api/experiments/{id}");
        assertThat(plan.stories())
                .filteredOn(s -> s.kind() == Story.Kind.ENTRY_POINT)
                .extracting(Story::title)
                .contains("POST /api/experiments/{id}");
        assertThat(plan.stories())
                .filteredOn(s -> s.kind() == Story.Kind.ENTRY_POINT)
                .flatExtracting(Story::steps)
                .contains(SUBTRACT);

        // facts.json: rebuilt with tiers 1 to 4 and the GraphQL schema check
        FactsPack pack = facts.at(PR, head).orElseThrow();
        assertThat(pack.mergeBase()).isEqualTo(base);
        assertThat(pack.facts())
                .extracting(Fact::kind)
                .contains(
                        FactKind.SIZE,
                        FactKind.CHANGED_SYMBOL,
                        FactKind.TEST_REACH,
                        FactKind.CHANGE_KIND,
                        FactKind.ENTRY_POINT_REACHED,
                        FactKind.GRAPH_DIFF,
                        FactKind.RISK);
        assertThat(pack.facts())
                .filteredOn(f -> f.kind() == FactKind.ENTRY_POINT_REACHED)
                .extracting(Fact::payloadJson)
                .anySatisfy(p -> assertThat(p).contains("POST /api/experiments/{id}"))
                .anySatisfy(p ->
                        assertThat(p).contains("\"check\":\"graphql-schema\"").contains("Query.archivedExperiments"));
        assertThat(pack.facts())
                .filteredOn(f -> f.kind() == FactKind.RISK)
                .singleElement()
                .satisfies(f -> assertThat(f.payloadJson()).contains("U1"));

        // A second analyse of the head does nothing
        Job again = queue.enqueue(
                new EnqueueRequest(JobType.ANALYSE, OptionalInt.of(PR.value()), head.hex(), "{}", JobPriority.USER));
        await(
                "the second analyse to end",
                () -> queue.findById(again.id()).orElseThrow().status().isTerminal());
        assertThat(queue.findById(again.id()).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(events.after(again.id(), 0).stream().map(e -> e.summary()))
                .anySatisfy(s -> assertThat(s).startsWith("SUCCEEDED: ALREADY_DONE"));
        assertThat(facts.at(PR, head)).contains(pack);
    }

    @Test
    void anAnalyseBeforeTheHeadIsIndexedEndsIndexNotReadyAndTheIndexLandingAnalysesIt() throws Exception {
        CommitSha head = sha("pr102.head");
        CountDownLatch release = new CountDownLatch(1);
        IndexHandler real = indexHandler();
        start(new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                if (queue.findById(job)
                        .orElseThrow()
                        .headSha()
                        .filter(head.hex()::equals)
                        .isPresent()) {
                    assertThat(release.await(5, TimeUnit.MINUTES)).isTrue();
                }
                real.handle(job, params, context);
            }

            @Override
            public boolean isDeterministic() {
                return true;
            }

            @Override
            public List<String> stages() {
                return real.stages();
            }
        });
        queue.enqueue(new EnqueueRequest(
                JobType.SYNC,
                OptionalInt.of(PR.value()),
                "",
                SyncParams.serialise(new SyncParams(PR, null, null, "master", List.of())),
                JobPriority.USER));
        await(
                "the head's index to start",
                () -> jobs(JobType.INDEX).stream()
                        .anyMatch(j ->
                                j.headSha().filter(head.hex()::equals).isPresent() && j.status() == JobStatus.RUNNING));

        Job early = queue.enqueue(
                new EnqueueRequest(JobType.ANALYSE, OptionalInt.of(PR.value()), head.hex(), "{}", JobPriority.USER));
        await("the early analyse to end", () -> status(early.id()).isTerminal());

        Job ended = queue.findById(early.id()).orElseThrow();
        assertThat(ended.status()).isEqualTo(JobStatus.FAILED);
        assertThat(ended.error().orElseThrow())
                .startsWith("INDEX_NOT_READY: ")
                .contains("the head " + head.shortHex() + ": its index is queued");
        assertThat(StoredPlans.sqlite(db.dataSource()).plan(PR, head)).isEmpty();

        release.countDown();
        await(
                "the analyse the index enqueued to end",
                () -> jobs(JobType.ANALYSE).stream()
                        .anyMatch(j -> !j.id().equals(early.id()) && j.status().isTerminal()));
        Job later = jobs(JobType.ANALYSE).stream()
                .filter(j -> !j.id().equals(early.id()))
                .findFirst()
                .orElseThrow();
        assertThat(later.status()).as("%s", later.error()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(StoredPlans.sqlite(db.dataSource())
                        .analysed(PR, head)
                        .orElseThrow()
                        .indexAvailable())
                .isTrue();
    }

    /** Registers the handlers, the scheduler with its analyse hook, and starts the queue. */
    private void start(JobHandler index) throws IOException {
        GitModule gitModule = new GitModule(runner);
        CodeFacts code = new SqliteCodeFacts(indexDb.dataSource());
        InMemoryFindings findings = new InMemoryFindings(gitModule.objects(main), gitModule.diffs(main), ids);
        AnalyseHandler analyse = new AnalyseHandler(new AnalyseHandler.Ports(
                queue::findById,
                snapshots,
                gitModule.objects(main),
                gitModule.diffs(main),
                IndexReadiness.of(indexDb.dataSource(), () -> queue),
                code,
                new GraphCodeIntel(code, GraphLimits.DEFAULT),
                findings,
                facts,
                FactsBuilder.tier1(findings, clock),
                code.compileErrors(),
                Optional.empty(),
                Optional.empty(),
                store::entryPointCheck,
                db.dataSource(),
                events,
                clock));
        queue.registerHandler(JobType.SYNC, syncHandler());
        queue.registerHandler(JobType.INDEX, index);
        queue.registerHandler(JobType.ANALYSE, analyse);
        scheduler = new IndexScheduler(
                new IndexScheduler.Ports(() -> queue, snapshots, gitModule.objects(main), indexDb.dataSource()),
                new IndexPruner(new IndexPruner.Ports(
                        snapshots, findings, () -> queue, gitModule.objects(main), indexDb.dataSource())));
        scheduler.analyseWith(new AnalyseTrigger(
                () -> queue, snapshots, IndexReadiness.of(indexDb.dataSource(), () -> queue), db.dataSource()));
        scheduler.subscribe(events);
        queue.start();
    }

    private IndexHandler indexHandler() {
        return new IndexHandler(
                new IndexSettings(runs, IndexerConfig.jdkOnly(runs.resolve("unused")), new IndexSettings.InProcess()),
                new IndexHandler.Ports(
                        queue::findById,
                        new GitModule(runner).objects(main),
                        indexDb.dataSource(),
                        runner,
                        events,
                        clock));
    }

    private SyncHandler syncHandler() throws IOException {
        Path scripts = temp.resolve("skill/scripts");
        Files.createDirectories(scripts);
        Path script = scripts.resolve("pr_context.sh");
        Files.copy(fixtures().resolve("workflows/analyse/skill/scripts/pr_context.sh"), script);
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        Path gh = temp.resolve("bin/gh");
        Files.createDirectories(gh.getParent());
        Files.writeString(gh, "#!/bin/sh\necho 'gh is not called by these tests' >&2\nexit 1\n");
        Files.setPosixFilePermissions(gh, PosixFilePermissions.fromString("rwxr-xr-x"));
        SyncSettings settings = new SyncSettings(
                gh,
                Optional.empty(),
                scripts,
                "https://github.com/netspringio/netspring",
                main,
                runs,
                Path.of(System.getProperty("java.home"), "bin", "java"),
                System.getProperty("java.class.path"),
                "dev.joao.skeptic.workflows.sync.TestRecorderMain",
                Optional.empty());
        GitModule git = new GitModule(runner);
        return new SyncHandler(
                git.mainClone(main, settings.githubRepoUrl()),
                git.objects(main),
                git.diffs(main),
                snapshots,
                new FactsBuilder(List.of(), clock),
                facts,
                runner,
                settings,
                clock);
    }

    private JobStatus status(JobId job) {
        return queue.findById(job).orElseThrow().status();
    }

    private List<Job> jobs(JobType type) {
        return queue.list(JobFilter.all()).stream()
                .filter(j -> j.type() == type)
                .toList();
    }

    private CommitSha sha(String key) {
        return CommitSha.of(manifest.get(key).asString());
    }

    private void exec(Path dir, String... command) {
        ProcessResult result = runner.run(ProcessSpec.of(List.of(command))
                .in(dir)
                .env(Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1"))
                .timeout(Duration.ofSeconds(60))
                .build());
        assertThat(result.exitCode())
                .as("%s: %s", List.of(command), result.stderrText())
                .isZero();
    }

    /** Waits until {@code condition} holds. The bound only stops a broken test from hanging the build. */
    private static void await(String what, BooleanSupplier condition) {
        long failAfter = System.nanoTime() + Duration.ofMinutes(5).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - failAfter > 0) {
                throw new AssertionError("never happened: " + what);
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    private static Path fixtures() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            if (Files.isDirectory(current.resolve("fixtures/workflows/analyse"))) {
                return current.resolve("fixtures");
            }
            current = current.getParent();
        }
        throw new AssertionError("fixtures not found");
    }
}
