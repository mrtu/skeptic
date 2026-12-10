package dev.joao.skeptic.app.wiring;

import com.zaxxer.hikari.HikariDataSource;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.index.IndexModule;
import dev.joao.skeptic.index.IndexerConfig;
import dev.joao.skeptic.jobs.Downtime;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.store.SchemaMigrator;
import dev.joao.skeptic.store.SqliteDataSources;
import dev.joao.skeptic.workflows.index.IndexHandler;
import dev.joao.skeptic.workflows.index.IndexLauncher;
import dev.joao.skeptic.workflows.index.IndexPruner;
import dev.joao.skeptic.workflows.index.IndexScheduler;
import dev.joao.skeptic.workflows.index.IndexSettings;
import dev.joao.skeptic.workflows.index.MasterTips;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * The {@code index} job (DESIGN §5.1, §9.2): {@code index.db}, the handler, the scheduler that enqueues an index after
 * each successful sync, and the nightly run (master's tip, open PRs not indexed yet, prune).
 *
 * <p>Each index runs in a child JVM ({@link IndexMain}) capped at {@code skeptic.index.max-heap}, never in the app's
 * own: S1 measured 1.9 to 2.2 GB of heap per netspring commit, which the app would otherwise have to reserve for good,
 * a JDT bind can't be stopped from inside, and an out-of-memory error there would take every other job with it. The
 * child's heap goes back to the system when it exits, a cancel or a shutdown terminates it at once, and it stops by
 * itself if the app dies.
 *
 * <p>Properties, all optional, bound into {@link IndexProperties} and checked at start-up:
 *
 * <ul>
 *   <li>{@code skeptic.index.enabled} ({@code true}): {@code false} leaves the index job unregistered. {@code index.db}
 *       is opened either way, for the code endpoints and MCP tools
 *   <li>{@code skeptic.index.bazel-cache}: the Bazel repository cache's {@code content_addressable/sha256}, for the
 *       classpath and the pinned Immutables processor. Default: {@code /private/var/tmp/_bazel_<user>/cache/repos/v1/
 *       content_addressable/sha256} when it exists, else the JDK only
 *   <li>{@code skeptic.index.max-heap} ({@code 4g}), {@code skeptic.index.timeout} ({@code 15m}),
 *       {@code skeptic.index.in-process} ({@code false}, for development only)
 *   <li>{@code skeptic.index.nightly-at} ({@code 03:00}, UTC: the {@link Clock} bean is {@code Clock.systemUTC()}, also
 *       after a sleep)
 *   <li>{@code skeptic.index.readers} read connections, each waited for at most
 *       {@code skeptic.index.read-timeout} ({@code 2s}) before a read answers busy
 * </ul>
 *
 * <p>The child's classpath is {@code skeptic.sync.recorder-classpath} when set (the boot jar unpacked, as the install
 * sets it), else the app's own.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(IndexWiring.IndexProperties.class)
public class IndexWiring {

    /** Read connections to {@code index.db} of {@link IndexDatabase#open(Path)}. */
    static final int DEFAULT_READERS = 4;

    /**
     * Read connections the MCP tools can never all take (wave M3b review, NX-1): by default the pool has
     * {@code skeptic.mcp.max-concurrent-calls} plus these, so a file read, a hover or F12 always finds one while a
     * review's tool calls each hold one for their whole call.
     */
    static final int READERS_FOR_THE_UI = 2;

    /** How long a read waits for a free read connection before it is busy, by default. */
    static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(2);

    /**
     * {@code skeptic.index.*}, bound and checked at start-up, so a mistyped value stops the start with a message that
     * names the property instead of silently turning the index off. Every one is optional.
     *
     * @param enabled {@code false} leaves the index job unregistered
     * @param bazelCache the Bazel repository cache's {@code content_addressable/sha256}
     * @param maxHeap the child JVM's {@code -Xmx}
     * @param timeout the longest one index may run
     * @param inProcess index in the app's JVM, for development only
     * @param nightlyAt the time of the nightly index and prune, in UTC as the app's {@link Clock} reads it
     * @param readers read connections to {@code index.db}, so a hover never waits behind an agent's long search.
     *     Absent, {@code skeptic.mcp.max-concurrent-calls} plus {@link #READERS_FOR_THE_UI} (NX-1)
     * @param readTimeout the longest a read waits for a free read connection before it answers busy (503 in the API,
     *     {@code index_busy} in the MCP tools)
     */
    @ConfigurationProperties("skeptic.index")
    public record IndexProperties(
            @DefaultValue("true") boolean enabled,
            @Nullable String bazelCache,

            @DefaultValue(IndexSettings.ChildJvm.DEFAULT_MAX_HEAP)
            String maxHeap,

            @DefaultValue("15m") Duration timeout,
            @DefaultValue("false") boolean inProcess,
            @DefaultValue("03:00") LocalTime nightlyAt,
            @Nullable Integer readers,
            @DefaultValue("2s") Duration readTimeout) {
        public IndexProperties {
            if (readers != null && readers < 1) {
                throw new IllegalArgumentException("skeptic.index.readers must be at least 1: " + readers);
            }
            if (timeout.isNegative() || timeout.isZero()) {
                throw new IllegalArgumentException("skeptic.index.timeout must be positive: " + timeout);
            }
            if (readTimeout.isNegative() || readTimeout.isZero()) {
                throw new IllegalArgumentException("skeptic.index.read-timeout must be positive: " + readTimeout);
            }
            if (maxHeap.isBlank()) {
                throw new IllegalArgumentException("skeptic.index.max-heap must not be blank");
            }
        }

        /** Every default. */
        static IndexProperties defaults() {
            return new IndexProperties(
                    true,
                    null,
                    IndexSettings.ChildJvm.DEFAULT_MAX_HEAP,
                    IndexSettings.ChildJvm.DEFAULT_TIMEOUT,
                    false,
                    LocalTime.of(3, 0),
                    null,
                    DEFAULT_READ_TIMEOUT);
        }

        /**
         * The read connections to open: {@code readers} when set, else more than the MCP transport runs tool calls at
         * once, so the UI always finds one (NX-1).
         */
        int readers(SkepticProperties.Mcp mcp) {
            if (readers == null) {
                return mcp.maxConcurrentCalls() + READERS_FOR_THE_UI;
            }
            if (readers <= mcp.maxConcurrentCalls()) {
                log.warn(
                        "skeptic.index.readers ({}) is not above skeptic.mcp.max-concurrent-calls ({}): a review's tool"
                                + " calls can hold every read connection, and the code screen then answers busy",
                        readers,
                        mcp.maxConcurrentCalls());
            }
            return readers;
        }
    }

    /**
     * {@code index.db}, migrated: its own SQLite file in the data directory (DESIGN §12). Not a {@link DataSource} bean.
     *
     * @param dataSource for the index job's writes and lifecycle: one connection, as SQLite has one writer
     * @param reads for queries ({@code SqliteCodeFacts}, compile errors), a pool of several connections of its own: a
     *     hover never waits behind a running index's writes (WAL lets readers run beside the writer), nor behind an
     *     agent's long search holding its snapshot on another connection (APP4-1). A read that finds every connection
     *     busy past the read timeout fails as busy
     */
    public record IndexDatabase(DataSource dataSource, DataSource reads, Path file) implements AutoCloseable {
        /** Opens and migrates the file with the default read pool, creating it and its directory when missing. */
        public static IndexDatabase open(Path file) {
            return open(file, DEFAULT_READERS, DEFAULT_READ_TIMEOUT);
        }

        /** Opens and migrates the file with {@code readers} read connections, each waited for at most so long. */
        public static IndexDatabase open(Path file, int readers, Duration readTimeout) {
            Path normalised = file.toAbsolutePath().normalize();
            HikariDataSource writes = SqliteDataSources.open(normalised);
            try {
                SchemaMigrator.migrate(writes, List.of(IndexModule.SCHEMA));
                return new IndexDatabase(
                        writes, SqliteDataSources.openReaders(normalised, readers, readTimeout), normalised);
            } catch (RuntimeException e) {
                writes.close();
                throw e;
            }
        }

        @Override
        public void close() {
            try {
                if (reads instanceof HikariDataSource hikari) {
                    hikari.close();
                }
            } finally {
                if (dataSource instanceof HikariDataSource hikari) {
                    hikari.close();
                }
            }
        }
    }

    /** Opened whether or not the index job runs: the code endpoints and MCP tools read it either way. */
    @Bean(destroyMethod = "close")
    IndexDatabase indexDatabase(SkepticProperties skeptic, IndexProperties index) {
        return IndexDatabase.open(
                skeptic.dataDir().resolve("index.db"), index.readers(skeptic.mcp()), index.readTimeout());
    }

    /** Where a failed index run's log is kept, the newest few (N20-6): under the data directory, which outlives runs. */
    static Path logDir(SkepticProperties skeptic) {
        return skeptic.dataDir().resolve("index-logs").toAbsolutePath().normalize();
    }

    static IndexSettings settings(SkepticProperties skeptic, IndexDatabase database, IndexProperties index) {
        Path runRoot = skeptic.runRoot().toAbsolutePath().normalize();
        Optional<Path> cache = bazelCache(index.bazelCache(), System.getProperty("user.name"));
        IndexerConfig indexer =
                cache.map(c -> IndexerConfig.netspring(runRoot, c)).orElseGet(() -> IndexerConfig.jdkOnly(runRoot));
        if (cache.isEmpty()) {
            log.warn("No Bazel repository cache (skeptic.index.bazel-cache): indexes bind against the JDK only");
        }
        if (index.inProcess()) {
            log.warn("skeptic.index.in-process: indexes run in the app's JVM, uncapped and not cancellable");
            return new IndexSettings(runRoot, indexer, new IndexSettings.InProcess(), logDir(skeptic));
        }
        String recorderClasspath = skeptic.sync().recorderClasspath();
        String classpath = recorderClasspath != null && !recorderClasspath.isBlank()
                ? recorderClasspath
                : System.getProperty("java.class.path", "");
        return new IndexSettings(
                runRoot,
                indexer,
                new IndexSettings.ChildJvm(
                        Path.of(System.getProperty("java.home"), "bin", "java"),
                        classpath,
                        IndexMain.class.getName(),
                        database.file(),
                        index.maxHeap(),
                        index.timeout(),
                        List.of()),
                logDir(skeptic));
    }

    /** The configured cache, else Bazel's default on macOS when it exists. */
    static Optional<Path> bazelCache(@Nullable String configured, String user) {
        if (configured != null && !configured.isBlank()) {
            return Optional.of(Path.of(configured).toAbsolutePath().normalize());
        }
        Path fallback = Path.of("/private/var/tmp/_bazel_" + user, "cache/repos/v1/content_addressable/sha256");
        return Files.isDirectory(fallback) ? Optional.of(fallback) : Optional.empty();
    }

    /**
     * {@code skeptic.index.enabled} as {@link IndexProperties} binds it, so {@code on}, {@code yes} and {@code 1} turn
     * the job on as they turn the bound flag on. A condition that compares the text with {@code true} left the job off
     * for them without a word (wave M3b review, N20-5). Absent means on.
     */
    static final class IndexEnabled implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return !Boolean.FALSE.equals(Binder.get(context.getEnvironment())
                    .bind("skeptic.index.enabled", Boolean.class)
                    .orElse(Boolean.TRUE));
        }
    }

    /** The index job, its scheduler and the nightly run, unless {@code skeptic.index.enabled} is {@code false}. */
    @Configuration(proxyBeanMethods = false)
    @Conditional(IndexEnabled.class)
    static class Job {
        @Bean
        IndexSettings indexSettings(SkepticProperties skeptic, IndexDatabase database, IndexProperties index) {
            return settings(skeptic, database, index);
        }

        /**
         * The handler. Runs left indexing by a stopped app are marked failed here, before the queue starts and re-queues
         * their jobs.
         */
        @Bean
        IndexHandler indexHandler(
                IndexSettings settings,
                IndexDatabase database,
                ObjectProvider<JobQueue> queue,
                GitObjects git,
                ProcessRunner processes,
                JobEventStream events,
                Clock clock,
                ObjectProvider<Downtime> downtime) {
            // The export and the child wait out a DarkWake, and the child's timeout counts run time (JOB-2)
            IndexHandler handler = new IndexHandler(
                    settings,
                    new IndexHandler.Ports(
                            id -> queue.getObject().findById(id),
                            git,
                            database.dataSource(),
                            processes,
                            events,
                            clock,
                            downtime.getIfAvailable(Downtime::none)));
            int interrupted = handler.failInterrupted();
            if (interrupted > 0) {
                log.info("Marked {} index runs left by a stopped process as failed", interrupted);
            }
            return handler;
        }

        @Bean
        JobHandlers.Registration indexRegistration(IndexHandler handler) {
            return new JobHandlers.Registration(JobType.INDEX, handler);
        }

        @Bean
        IndexPruner indexPruner(
                PrSnapshots snapshots,
                FindingQuery findings,
                ObjectProvider<JobQueue> queue,
                GitObjects git,
                IndexDatabase database,
                DataSource dataSource) {
            // Master's tips in the app's own database (workflows V010), so a restart keeps them (WF4-3)
            return new IndexPruner(new IndexPruner.Ports(
                    snapshots, findings, queue::getObject, git, database.dataSource(), MasterTips.sqlite(dataSource)));
        }

        /** Follows the job events from the start, so every successful sync enqueues its index. */
        @Bean(destroyMethod = "close")
        IndexScheduler indexScheduler(
                ObjectProvider<JobQueue> queue,
                PrSnapshots snapshots,
                GitObjects git,
                IndexDatabase database,
                IndexPruner pruner,
                JobEventStream events) {
            IndexScheduler scheduler = new IndexScheduler(
                    new IndexScheduler.Ports(queue::getObject, snapshots, git, database.dataSource()), pruner);
            scheduler.subscribe(events);
            return scheduler;
        }

        /**
         * The nightly index of master and prune, every day at {@code skeptic.index.nightly-at} by the {@link Clock},
         * however long the laptop slept (WF4-5). One that fell due in sleep runs once the Mac has been awake for a
         * minute with the network not known down, never in a DarkWake (JOB-2).
         */
        @Bean
        DailyTask nightlyIndex(
                IndexScheduler scheduler, Clock clock, IndexProperties index, ObjectProvider<Downtime> downtime) {
            return DailyTask.at(
                    "nightly-index",
                    scheduler::nightly,
                    index.nightlyAt(),
                    clock,
                    downtime.getIfAvailable(Downtime::none));
        }
    }

    /** How long from now until the next {@code at}, in the clock's zone. Never zero: today's passed means tomorrow. */
    static Duration untilNext(LocalTime at, Clock clock) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        return Duration.between(now, DailyTask.nextAt(at, now));
    }

    /**
     * The index child JVM's entry point ({@link IndexSettings.ChildJvm}). Runs without Spring. Halts at once when the
     * app, its parent, dies.
     */
    public static final class IndexMain {
        private IndexMain() {}

        public static void main(String[] args) {
            System.exit(IndexLauncher.run(
                    args,
                    Clock.systemUTC(),
                    ProcessRunners.jdk(),
                    System.in,
                    () -> Runtime.getRuntime().halt(IndexLauncher.PARENT_GONE),
                    System.err));
        }
    }
}
