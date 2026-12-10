package dev.joao.skeptic.workflows.index;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RecordingJobEvents;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.index.IndexModule;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.index.IndexerConfig;
import dev.joao.skeptic.index.SqliteCodeFacts;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.store.TestDatabase;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/** An {@code index.db}, a small in-memory repository and the ports the index handler needs. */
final class IndexHarness implements AutoCloseable {
    static final String HELLO = """
            package io.x;

            class Hello {
                void greet() {
                    helper();
                }

                void helper() {}
            }
            """;

    static final String HELLO_WAVING = """
            package io.x;

            class Hello {
                void greet() {
                    helper();
                    wave();
                }

                void helper() {}

                void wave() {}
            }
            """;

    final TestDatabase indexDb = TestDatabase.create(IndexModule.SCHEMA);
    final MutableClock clock = new MutableClock(TestIndexMains.NOW);
    final RecordingJobEvents events = new RecordingJobEvents(clock);
    final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of("src/io/x/Hello.java", HELLO, "README.md", "hello\n"))
            .change("head", "base", Map.of("src/io/x/Hello.java", HELLO_WAVING))
            .commit("docs", List.of(), Map.of("README.md", "no Java here\n"))
            .ref("refs/remotes/origin/master", "base")
            .build());
    final Map<JobId, Job> jobs = new ConcurrentHashMap<>();
    final Path runs;
    private int nextJob;

    IndexHarness(Path temp) {
        this.runs = temp.resolve("runs");
    }

    CommitSha sha(String name) {
        return git.sha(name);
    }

    IndexStore store() {
        return new IndexStore(indexDb.dataSource());
    }

    SqliteCodeFacts facts() {
        return new SqliteCodeFacts(indexDb.dataSource());
    }

    IndexSettings inProcess() {
        return new IndexSettings(runs, IndexerConfig.jdkOnly(runs.resolve("unused")), new IndexSettings.InProcess());
    }

    IndexSettings child(Class<?> main, String maxHeap, Duration timeout) {
        return new IndexSettings(
                runs,
                IndexerConfig.jdkOnly(runs.resolve("unused")),
                new IndexSettings.ChildJvm(
                        Path.of(System.getProperty("java.home"), "bin", "java"),
                        System.getProperty("java.class.path"),
                        main.getName(),
                        indexDb.file(),
                        maxHeap,
                        timeout,
                        List.of("-XX:TieredStopAtLevel=1")));
    }

    IndexHandler handler(IndexSettings settings) {
        return new IndexHandler(
                settings,
                new IndexHandler.Ports(
                        id -> Optional.ofNullable(jobs.get(id)),
                        git,
                        indexDb.dataSource(),
                        ProcessRunners.jdk(),
                        events,
                        clock));
    }

    /** A handler whose down time is {@code downtime} (JOB-2). */
    IndexHandler handler(IndexSettings settings, dev.joao.skeptic.jobs.Downtime downtime) {
        return new IndexHandler(
                settings,
                new IndexHandler.Ports(
                        id -> Optional.ofNullable(jobs.get(id)),
                        git,
                        indexDb.dataSource(),
                        ProcessRunners.jdk(),
                        events,
                        clock,
                        downtime));
    }

    /** A running index job of {@code head}, as the queue would hand it over. */
    JobId job(String head) {
        nextJob++;
        JobId id = JobId.of(String.format("01JDXNDEX%017d", nextJob));
        jobs.put(id, job(id, JobType.INDEX, head));
        return id;
    }

    static Job job(JobId id, JobType type, String head) {
        Instant created = TestIndexMains.NOW;
        return new Job(
                id,
                type,
                OptionalInt.empty(),
                head.isEmpty() ? Optional.empty() : Optional.of(head),
                "{}",
                "",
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
                created,
                Optional.of(created),
                Optional.empty(),
                Optional.empty());
    }

    Path jobDir(JobId job) {
        return runs.resolve(job.value());
    }

    /** Waits until {@code condition} holds. The bound only stops a broken test from hanging the build. */
    static void await(String what, BooleanSupplier condition) {
        long failAfter = System.nanoTime() + Duration.ofMinutes(3).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - failAfter > 0) {
                throw new AssertionError("never happened: " + what);
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    @Override
    public void close() {
        indexDb.close();
    }
}
