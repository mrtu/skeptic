package dev.joao.skeptic.app.wiring;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.wiring.IndexWiring.IndexDatabase;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.index.IndexModule;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.store.SchemaMigrator;
import dev.joao.skeptic.store.SqliteDataSources;
import dev.joao.skeptic.workflows.index.IndexHandler;
import dev.joao.skeptic.workflows.index.IndexPruner;
import dev.joao.skeptic.workflows.index.IndexScheduler;
import dev.joao.skeptic.workflows.index.IndexSettings;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The real wiring of the index job: {@code index.db} in the data directory, migrated, with the runs a stopped app left
 * indexing marked failed before the queue starts; the handler registered for {@link JobType#INDEX} with a child JVM
 * capped by the properties; the scheduler following the app's job events; the nightly task.
 */
@SpringBootTest
@ActiveProfiles("test")
class IndexWiringTest {
    private static final Path DATA = tempDir();
    private static final CommitSha LEFT_INDEXING = CommitSha.of("a".repeat(40));
    private static final CommitSha HEAD = CommitSha.of("b".repeat(40));
    private static final CommitSha MERGE_BASE = CommitSha.of("c".repeat(40));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        // A run a stopped app left indexing, in the index.db the context will open
        try (HikariDataSource db = SqliteDataSources.open(DATA.resolve("index.db"))) {
            SchemaMigrator.migrate(db, List.of(IndexModule.SCHEMA));
            new IndexStore(db).begin(LEFT_INDEXING, Instant.parse("2026-12-01T10:00:00Z"));
        }
        registry.add("skeptic.data-dir", DATA::toString);
        registry.add("skeptic.run-root", () -> DATA.resolve("runs").toString());
        registry.add("skeptic.index.max-heap", () -> "3g");
        registry.add("skeptic.index.timeout", () -> "7m");
        registry.add(
                "skeptic.index.bazel-cache", () -> DATA.resolve("bazel-cache").toString());
        registry.add("skeptic.sync.recorder-classpath", () -> "/app/classes:/app/lib/*");
    }

    @Autowired
    JobHandlers handlers;

    @Autowired
    IndexDatabase database;

    @Autowired
    IndexSettings settings;

    @Autowired
    JobQueue queue;

    @Autowired
    JobEventStream events;

    @Autowired
    DataSource dataSource;

    @Autowired
    List<DailyTask> dailyTasks;

    @Autowired
    IndexScheduler scheduler;

    @Autowired
    IndexPruner pruner;

    /** The tips the nightly indexed are kept in the app's database, so a restart does not forget them (WF4-3). */
    @Test
    void masterTipsAreKeptInTheAppsDatabase() {
        CommitSha tip = CommitSha.of("d".repeat(40));

        pruner.recordMasterTip(tip);

        assertThat(JdbcClient.create(dataSource)
                        .sql("SELECT sha FROM index_master_tip ORDER BY id DESC LIMIT 1")
                        .query(String.class)
                        .single())
                .isEqualTo(tip.hex());
    }

    @Test
    void theIndexHandlerIsRegisteredWithItsStages() {
        assertThat(handlers.handler(JobType.INDEX)).containsInstanceOf(IndexHandler.class);
        assertThat(handlers.stages(JobType.INDEX)).containsExactly("export", "index");
    }

    @Test
    void indexDbIsItsOwnFileInTheDataDirectoryAndRunsLeftIndexingFailedAtStartUp() {
        assertThat(database.file()).isEqualTo(DATA.resolve("index.db").toAbsolutePath());
        assertThat(database.dataSource()).isNotSameAs(dataSource);

        var report = new IndexStore(database.dataSource()).report(LEFT_INDEXING).orElseThrow();
        assertThat(report.state()).isEqualTo(IndexStatus.State.FAILED);
        assertThat(report.error()).contains("interrupted");
    }

    @Test
    void indexesRunInAChildJvmCappedByTheProperties() {
        assertThat(settings.runBaseDir()).isEqualTo(DATA.resolve("runs").toAbsolutePath());
        assertThat(settings.indexer().bazelCache())
                .contains(DATA.resolve("bazel-cache").toAbsolutePath());
        assertThat(settings.indexer().immutables()).isPresent();
        IndexSettings.ChildJvm child = (IndexSettings.ChildJvm) settings.execution();
        assertThat(child.maxHeap()).isEqualTo("3g");
        assertThat(child.timeout()).isEqualTo(Duration.ofMinutes(7));
        assertThat(child.mainClass()).isEqualTo(IndexWiring.IndexMain.class.getName());
        assertThat(child.classpath()).isEqualTo("/app/classes:/app/lib/*");
        assertThat(child.indexDb()).isEqualTo(database.file());
        assertThat(child.java()).isEqualTo(Path.of(System.getProperty("java.home"), "bin", "java"));
        // A failed run's log is kept under the data directory, not the run root (wave M3b review, N20-6)
        assertThat(settings.logDir()).isEqualTo(DATA.resolve("index-logs").toAbsolutePath());
    }

    @Test
    void theNightlyIndexRunsOnceADay() {
        assertThat(dailyTasks).anySatisfy(task -> {
            assertThat(task.period()).isEqualTo(Duration.ofDays(1));
            assertThat(task.isRunning()).isTrue();
        });
        assertThat(dailyTasks).hasSizeGreaterThanOrEqualTo(2);
    }

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("nightlyIndex")
    DailyTask nightly;

    @Autowired
    java.time.Clock clock;

    /**
     * Wave M3b review, N20-8: the nightly is a wall-clock task due at {@code skeptic.index.nightly-at} by the app's clock,
     * not a fixed-rate delay that drifts with every sleep (WF4-5). Nothing pinned the bean.
     */
    @Test
    void theNightlyIsDueAtItsTimeByTheAppsClock() {
        java.time.ZonedDateTime due = nightly.nextDue().orElseThrow();
        java.time.ZonedDateTime now = java.time.ZonedDateTime.now(clock);

        assertThat(due.toLocalTime()).isEqualTo(java.time.LocalTime.of(3, 0));
        assertThat(due.getZone()).isEqualTo(clock.getZone());
        assertThat(due).isAfter(now);
        assertThat(Duration.between(now, due)).isLessThanOrEqualTo(Duration.ofDays(1));
        assertThat(nightly.period()).isEqualTo(Duration.ofDays(1));
    }

    @Test
    void aSucceededSyncEnqueuesTheIndexOfItsHeadAndMergeBase() {
        // A sync that succeeded, as the queue records it, then its ending event
        JobId sync = JobId.of("01JDXNDEXSYNC0000000000001");
        JdbcClient jdbc = JdbcClient.create(dataSource);
        jdbc.sql("""
                        INSERT INTO job (id, type, pr_number, head_sha, params_json, params_hash, status, priority,
                            created_at)
                        VALUES (?, 'SYNC', 7001, NULL, '{}', ?, 'SUCCEEDED', 1, '2026-12-08T10:00:00Z')
                        """).params(sync.value(), sync.value()).update();
        jdbc.sql("INSERT INTO stage_result (job_id, stage, status, payload_json) VALUES (?, ?, 'SUCCEEDED', ?)")
                .params(
                        sync.value(),
                        "refs",
                        "{\"pr\":7001,\"head\":\"" + HEAD.hex() + "\",\"baseTip\":\"" + MERGE_BASE.hex()
                                + "\",\"baseRef\":\"master\",\"stackParents\":[]}")
                .update();
        jdbc.sql("INSERT INTO stage_result (job_id, stage, status, payload_json) VALUES (?, ?, 'SUCCEEDED', ?)")
                .params(sync.value(), "job-clone", MERGE_BASE.hex())
                .update();

        events.emit(sync, "succeeded", "synced");

        await("the index jobs to be enqueued", () -> indexJobs().size() == 2);
        assertThat(indexJobs())
                .extracting(j -> j.headSha().orElseThrow())
                .containsExactlyInAnyOrder(HEAD.hex(), MERGE_BASE.hex());
        assertThat(scheduler).isNotNull();
    }

    private List<Job> indexJobs() {
        return queue.list(JobFilter.all()).stream()
                .filter(j -> j.type() == JobType.INDEX)
                .filter(j -> j.headSha().equals(Optional.of(HEAD.hex()))
                        || j.headSha().equals(Optional.of(MERGE_BASE.hex())))
                .toList();
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-index-wiring")
                    .toAbsolutePath()
                    .toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
