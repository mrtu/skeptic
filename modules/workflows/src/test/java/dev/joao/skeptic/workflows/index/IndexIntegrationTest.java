package dev.joao.skeptic.workflows.index;

import static dev.joao.skeptic.workflows.index.IndexHarness.await;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.index.IndexModule;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.index.IndexerConfig;
import dev.joao.skeptic.index.SqliteCodeFacts;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import dev.joao.skeptic.workflows.sync.SyncHandler;
import dev.joao.skeptic.workflows.sync.SyncSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The index job end to end on {@code fixtures/minispring} committed into a temporary repository: the real sync
 * handler, the real queue, the scheduler following its events and the index handler with a child JVM. A sync of PR
 * 101 enqueues the index of its head and merge-base, both end {@code READY}, their exports are gone, and
 * {@code CodeFacts} answers for the head. No network, {@code gh} or netspring.
 */
class IndexIntegrationTest {
    private static final PrNumber PR = PrNumber.of(101);
    private static final SymbolId SUBTRACT = SymbolId.of("io.example.polymon.overloads.Calculator#subtract(int,int)");
    private static final SymbolId ADD = SymbolId.of("io.example.polymon.overloads.Calculator#add(int,int)");

    @TempDir
    Path temp;

    private final MutableClock clock = new MutableClock(TestIndexMains.NOW);
    private final UlidGenerator ids = new UlidGenerator(clock, new Random(5));
    private final ProcessRunner runner = ProcessRunners.jdk();
    private final TestDatabase indexDb = TestDatabase.create(IndexModule.SCHEMA);
    private final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA, WorkflowsModule.SCHEMA);
    private final JobEventStream events = JobsModule.events(db.dataSource(), clock);
    private final PrSnapshots snapshots = WorkflowsModule.prSnapshots(db.dataSource());
    private final IndexStore store = new IndexStore(indexDb.dataSource());
    private JobQueue queue;
    private IndexScheduler scheduler;
    private Path main;
    private Path runs;
    private JsonNode manifest;

    @BeforeEach
    void setUp() throws IOException {
        Path origin = temp.resolve("origin");
        exec(temp, "bash", fixtures().resolve("workflows/index/make-repo.sh").toString(), origin.toString());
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
    void aSyncEnqueuesTheIndexOfItsHeadAndMergeBaseWhichEndReadyWithFactsForTheHead() throws Exception {
        IndexHandler index = start();
        assertThat(index.failInterrupted()).isZero();

        Job sync = queue.enqueue(new EnqueueRequest(
                JobType.SYNC,
                OptionalInt.of(PR.value()),
                "",
                SyncParams.serialise(new SyncParams(PR, null, null, "master", List.of())),
                JobPriority.USER));

        await("the sync to end", () -> status(sync.id()).isTerminal());
        assertThat(queue.findById(sync.id()).orElseThrow().error()).isEmpty();
        assertThat(status(sync.id())).isEqualTo(JobStatus.SUCCEEDED);
        await(
                "two index jobs to end",
                () -> indexJobs().size() == 2
                        && indexJobs().stream().allMatch(j -> j.status().isTerminal()));

        CommitSha head = sha("pr101.head");
        CommitSha base = sha("base");
        assertThat(indexJobs())
                .allSatisfy(j -> assertThat(j.status()).as("%s", j.error()).isEqualTo(JobStatus.SUCCEEDED))
                .extracting(j -> j.headSha().orElseThrow())
                .containsExactlyInAnyOrder(head.hex(), base.hex());
        assertThat(store.report(head).orElseThrow().state()).isEqualTo(IndexStatus.State.READY);
        assertThat(store.report(base).orElseThrow().state()).isEqualTo(IndexStatus.State.READY);
        assertThat(store.report(head).orElseThrow().files()).isEqualTo(56);
        // The temporary exports are gone
        for (Job job : indexJobs()) {
            assertThat(runs.resolve(job.id().value())).doesNotExist();
            assertThat(queue.stages(job.id())).extracting(s -> s.stage()).containsExactly("export", "index");
        }
        // CodeFacts answers for the head, and the base doesn't have the PR's method
        SqliteCodeFacts facts = new SqliteCodeFacts(indexDb.dataSource());
        assertThat(facts.symbol(head, SUBTRACT)).isPresent();
        assertThat(facts.symbol(base, SUBTRACT)).isEmpty();
        assertThat(facts.referencesTo(head, ADD))
                .extracting(ReferenceFact::from)
                .contains(SUBTRACT);
    }

    @Test
    void anIndexInterruptedByAStopIsMarkedFailedAtStartUpAndRunsAgain() throws Exception {
        CommitSha base = sha("base");
        // A previous process began the run and died: its job RUNNING, its run INDEXING
        store.begin(base, TestIndexMains.NOW);
        JobId job = JobId.of(ids.next());
        db.jdbc()
                .sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                            created_at, started_at)
                        VALUES (?, 'INDEX', NULL, ?, '{}', ?, 'RUNNING', 3, ?, ?)
                        """)
                .params(
                        job.value(),
                        base.hex(),
                        job.value(),
                        clock.instant().toString(),
                        clock.instant().toString())
                .update();
        Files.createDirectories(runs.resolve(job.value()).resolve("src"));

        IndexHandler index = handler();
        assertThat(index.failInterrupted()).isEqualTo(1);
        assertThat(store.report(base).orElseThrow().state()).isEqualTo(IndexStatus.State.FAILED);
        queue.registerHandler(JobType.INDEX, index);
        queue.start();

        await("the re-queued index to end", () -> status(job).isTerminal());
        assertThat(status(job)).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.report(base).orElseThrow().state()).isEqualTo(IndexStatus.State.READY);
        assertThat(runs.resolve(job.value())).doesNotExist();
    }

    /** Registers the sync and index handlers, subscribes the scheduler and starts the queue. */
    private IndexHandler start() throws IOException {
        IndexHandler index = handler();
        queue.registerHandler(JobType.SYNC, syncHandler());
        queue.registerHandler(JobType.INDEX, index);
        scheduler = new IndexScheduler(
                new IndexScheduler.Ports(
                        () -> queue, snapshots, new GitModule(runner).objects(main), indexDb.dataSource()),
                new IndexPruner(new IndexPruner.Ports(
                        snapshots,
                        new dev.joao.skeptic.core.testing.InMemoryFindings(
                                new GitModule(runner).objects(main), new GitModule(runner).diffs(main), ids),
                        () -> queue,
                        new GitModule(runner).objects(main),
                        indexDb.dataSource())));
        scheduler.subscribe(events);
        queue.start();
        return index;
    }

    private IndexHandler handler() {
        IndexSettings settings = new IndexSettings(
                runs,
                IndexerConfig.jdkOnly(runs.resolve("unused")),
                new IndexSettings.ChildJvm(
                        Path.of(System.getProperty("java.home"), "bin", "java"),
                        System.getProperty("java.class.path"),
                        TestIndexMains.Real.class.getName(),
                        indexDb.file(),
                        "512m",
                        IndexSettings.ChildJvm.DEFAULT_TIMEOUT,
                        List.of()));
        return new IndexHandler(
                settings,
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
        Files.copy(fixtures().resolve("workflows/index/skill/scripts/pr_context.sh"), script);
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
                new InMemoryFactsStore(),
                runner,
                settings,
                clock);
    }

    private JobStatus status(JobId job) {
        return queue.findById(job).orElseThrow().status();
    }

    private List<Job> indexJobs() {
        return queue.list(JobFilter.all()).stream()
                .filter(j -> j.type() == JobType.INDEX)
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

    private static Path fixtures() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            if (Files.isDirectory(current.resolve("fixtures/workflows/index"))) {
                return current.resolve("fixtures");
            }
            current = current.getParent();
        }
        throw new AssertionError("fixtures not found");
    }
}
