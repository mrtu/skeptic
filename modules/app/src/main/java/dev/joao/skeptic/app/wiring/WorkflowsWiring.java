package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.app.RecorderMain;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.wiring.GitWiring.MainCloneLocation;
import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.git.MainClone;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.store.ModuleSchema;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.cleanup.RunDirectoryCleanup;
import dev.joao.skeptic.workflows.facts.FactsStores;
import dev.joao.skeptic.workflows.sync.SyncHandler;
import dev.joao.skeptic.workflows.sync.SyncSettings;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.function.Function;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * PR snapshots, facts packs and the sync handler (DESIGN §6.1). Sync is registered for {@link JobType#SYNC} only
 * when {@code gh} can be found: without it every sync would fail, so the API refuses SYNC jobs instead.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class WorkflowsWiring {

    @Bean
    ModuleSchema workflowsSchema() {
        return WorkflowsModule.SCHEMA;
    }

    @Bean
    PrSnapshots prSnapshots(DataSource dataSource, MigratedSchema migrated) {
        return WorkflowsModule.prSnapshots(dataSource);
    }

    @Bean
    FactsStore factsStore(DataSource dataSource, MigratedSchema migrated) {
        return FactsStores.sqlite(dataSource);
    }

    /**
     * The sync settings, empty when {@code gh} can't be found. The previous review is read from
     * {@link SkepticProperties#reviewsDir()}, where the review handler promotes it.
     */
    static Optional<SyncSettings> syncSettings(SkepticProperties skeptic, MainCloneLocation clone) {
        SkepticProperties.Sync sync = skeptic.sync();
        Function<String, Optional<Path>> onPath = name -> findExecutable(name, System.getenv("PATH"));
        Optional<Path> gh = resolve(sync.ghPath(), "gh", onPath);
        if (gh.isEmpty()) {
            log.warn("gh not found (skeptic.sync.gh-path or PATH): SYNC jobs are refused");
            return Optional.empty();
        }
        Optional<Path> linear = resolve(sync.linearPath(), "linear", onPath);
        String classpath =
                sync.recorderClasspath() != null ? sync.recorderClasspath() : System.getProperty("java.class.path", "");
        return Optional.of(new SyncSettings(
                gh.get(),
                linear,
                skeptic.skillDir().resolve("scripts").toAbsolutePath().normalize(),
                clone.githubUrl(),
                clone.path(),
                skeptic.runRoot().toAbsolutePath().normalize(),
                Path.of(System.getProperty("java.home"), "bin", "java"),
                classpath,
                RecorderMain.class.getName(),
                // The directory reviews are promoted to: a re-review's sync records rebase_check.sh with the
                // previous review's Base SHA and Reviewed at head rows (X1)
                Optional.of(skeptic.reviewsDir())));
    }

    /**
     * The 30-day expiry of run directories (DESIGN §5.5), swept once a day, first ten minutes after the start so it
     * never slows the start-up (FIX-9 follow-up).
     */
    @Bean
    DailyTask runDirectoryCleanup(RunDirectoryCleanup cleanup) {
        return new DailyTask("run-directory-cleanup", cleanup::sweep, Duration.ofMinutes(10), Duration.ofDays(1));
    }

    /**
     * The cleanup with the drafts sink: deleting the run of a review that can no longer be resumed discards its live
     * drafts (F9-5, N12-1).
     */
    @Bean
    RunDirectoryCleanup runDirectoryCleanupSweep(
            SkepticProperties skeptic,
            ObjectProvider<JobQueue> queue,
            PrSnapshots snapshots,
            FindingQuery findings,
            SubmissionSink drafts,
            DataSource dataSource,
            Clock clock) {
        return new RunDirectoryCleanup(new RunDirectoryCleanup.Ports(
                skeptic.runRoot().toAbsolutePath().normalize(),
                queue::getObject,
                snapshots,
                findings,
                dataSource,
                clock,
                Optional.of(drafts)));
    }

    /** No bean ({@code null}) when {@code gh} can't be found. */
    @Bean
    JobHandlers.@Nullable Registration syncRegistration(
            SkepticProperties skeptic,
            MainCloneLocation clone,
            MainClone mainClone,
            GitObjects gitObjects,
            DiffSource diffSource,
            PrSnapshots prSnapshots,
            FactsBuilder factsBuilder,
            FactsStore factsStore,
            ProcessRunner processRunner,
            Clock clock) {
        return syncSettings(skeptic, clone)
                .map(s -> new JobHandlers.Registration(
                        JobType.SYNC,
                        new SyncHandler(
                                mainClone,
                                gitObjects,
                                diffSource,
                                prSnapshots,
                                factsBuilder,
                                factsStore,
                                processRunner,
                                s,
                                clock)))
                .orElse(null);
    }

    /**
     * An absolute path as given, or a bare name (the configured one, else {@code fallback}) looked up on
     * {@code PATH}. A relative path with a slash is resolved against the working directory.
     */
    static Optional<Path> resolve(
            @Nullable String configured, String fallback, Function<String, Optional<Path>> onPath) {
        String name = configured == null || configured.isBlank() ? fallback : configured;
        if (name.contains(File.separator)) {
            Path path = Path.of(name).toAbsolutePath().normalize();
            return Files.isExecutable(path) ? Optional.of(path) : Optional.empty();
        }
        return onPath.apply(name);
    }

    /** The first executable {@code name} in the directories of {@code path}, as an absolute path. */
    static Optional<Path> findExecutable(String name, @Nullable String path) {
        if (path == null) {
            return Optional.empty();
        }
        return Arrays.stream(path.split(File.pathSeparator))
                .filter(dir -> !dir.isBlank())
                .map(dir -> Path.of(dir).toAbsolutePath().normalize().resolve(name))
                .filter(Files::isRegularFile)
                .filter(Files::isExecutable)
                .findFirst();
    }
}
