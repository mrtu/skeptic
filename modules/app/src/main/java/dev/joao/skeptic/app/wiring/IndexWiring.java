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
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.store.SchemaMigrator;
import dev.joao.skeptic.store.SqliteDataSources;
import dev.joao.skeptic.workflows.index.IndexHandler;
import dev.joao.skeptic.workflows.index.IndexLauncher;
import dev.joao.skeptic.workflows.index.IndexPruner;
import dev.joao.skeptic.workflows.index.IndexScheduler;
import dev.joao.skeptic.workflows.index.IndexSettings;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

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
 * <p>Properties, all optional:
 *
 * <ul>
 *   <li>{@code skeptic.index.enabled} ({@code true}): {@code false} leaves the index job unregistered. {@code index.db}
 *       is opened either way, for the code endpoints and MCP tools
 *   <li>{@code skeptic.index.bazel-cache}: the Bazel repository cache's {@code content_addressable/sha256}, for the
 *       classpath and the pinned Immutables processor. Default: {@code /private/var/tmp/_bazel_<user>/cache/repos/v1/
 *       content_addressable/sha256} when it exists, else the JDK only
 *   <li>{@code skeptic.index.max-heap} ({@code 4g}), {@code skeptic.index.timeout} ({@code 15m}),
 *       {@code skeptic.index.in-process} ({@code false}, for development only)
 *   <li>{@code skeptic.index.nightly-at} ({@code 03:00}, local time)
 * </ul>
 *
 * <p>The child's classpath is {@code skeptic.sync.recorder-classpath} when set (the boot jar unpacked, as the install
 * sets it), else the app's own.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class IndexWiring {

    /**
     * {@code index.db}, migrated: its own SQLite file in the data directory (DESIGN §12). Not a {@link DataSource} bean.
     *
     * @param dataSource for the index job's writes and lifecycle: one connection, as SQLite has one writer
     * @param reads for queries ({@code SqliteCodeFacts}, compile errors), a pool of its own so a hover or a caller
     *     search never waits behind a running index's writes (WAL lets readers run beside the writer)
     */
    public record IndexDatabase(DataSource dataSource, DataSource reads, Path file) implements AutoCloseable {
        /** Opens and migrates the file, creating it and its directory when missing. */
        public static IndexDatabase open(Path file) {
            Path normalised = file.toAbsolutePath().normalize();
            HikariDataSource writes = SqliteDataSources.open(normalised);
            try {
                SchemaMigrator.migrate(writes, List.of(IndexModule.SCHEMA));
                return new IndexDatabase(writes, SqliteDataSources.open(normalised), normalised);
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
    IndexDatabase indexDatabase(SkepticProperties skeptic) {
        return IndexDatabase.open(skeptic.dataDir().resolve("index.db"));
    }

    static IndexSettings settings(SkepticProperties skeptic, IndexDatabase database, Environment env) {
        Path runRoot = skeptic.runRoot().toAbsolutePath().normalize();
        Optional<Path> cache =
                bazelCache(env.getProperty("skeptic.index.bazel-cache"), System.getProperty("user.name"));
        IndexerConfig indexer =
                cache.map(c -> IndexerConfig.netspring(runRoot, c)).orElseGet(() -> IndexerConfig.jdkOnly(runRoot));
        if (cache.isEmpty()) {
            log.warn("No Bazel repository cache (skeptic.index.bazel-cache): indexes bind against the JDK only");
        }
        if (env.getProperty("skeptic.index.in-process", Boolean.class, false)) {
            log.warn("skeptic.index.in-process: indexes run in the app's JVM, uncapped and not cancellable");
            return new IndexSettings(runRoot, indexer, new IndexSettings.InProcess());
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
                        env.getProperty("skeptic.index.max-heap", IndexSettings.ChildJvm.DEFAULT_MAX_HEAP),
                        env.getProperty(
                                "skeptic.index.timeout", Duration.class, IndexSettings.ChildJvm.DEFAULT_TIMEOUT),
                        List.of()));
    }

    /** The configured cache, else Bazel's default on macOS when it exists. */
    static Optional<Path> bazelCache(@org.jspecify.annotations.Nullable String configured, String user) {
        if (configured != null && !configured.isBlank()) {
            return Optional.of(Path.of(configured).toAbsolutePath().normalize());
        }
        Path fallback = Path.of("/private/var/tmp/_bazel_" + user, "cache/repos/v1/content_addressable/sha256");
        return Files.isDirectory(fallback) ? Optional.of(fallback) : Optional.empty();
    }

    /** The index job, its scheduler and the nightly run, unless {@code skeptic.index.enabled} is {@code false}. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "skeptic.index.enabled", havingValue = "true", matchIfMissing = true)
    static class Job {
        @Bean
        IndexSettings indexSettings(SkepticProperties skeptic, IndexDatabase database, Environment env) {
            return settings(skeptic, database, env);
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
                Clock clock) {
            IndexHandler handler = new IndexHandler(
                    settings,
                    new IndexHandler.Ports(
                            id -> queue.getObject().findById(id),
                            git,
                            database.dataSource(),
                            processes,
                            events,
                            clock));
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
                IndexDatabase database) {
            return new IndexPruner(
                    new IndexPruner.Ports(snapshots, findings, queue::getObject, git, database.dataSource()));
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

        /** The nightly index of master and prune, first at {@code skeptic.index.nightly-at}, then every day. */
        @Bean
        DailyTask nightlyIndex(IndexScheduler scheduler, Clock clock, Environment env) {
            LocalTime at = env.getProperty("skeptic.index.nightly-at", LocalTime.class, LocalTime.of(3, 0));
            return new DailyTask("nightly-index", scheduler::nightly, untilNext(at, clock), Duration.ofDays(1));
        }
    }

    /** How long from now until the next {@code at}, in the clock's zone. Never zero: today's passed means tomorrow. */
    static Duration untilNext(LocalTime at, Clock clock) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        ZonedDateTime next = now.with(at);
        if (!next.isAfter(now)) {
            next = next.plusDays(1);
        }
        return Duration.between(now, next);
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
