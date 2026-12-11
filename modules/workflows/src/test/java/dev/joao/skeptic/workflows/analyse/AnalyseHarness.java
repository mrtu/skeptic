package dev.joao.skeptic.workflows.analyse;

import dev.joao.skeptic.analyse.changes.IndexAvailability;
import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RecordingJobEvents;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.graph.GraphCodeIntel;
import dev.joao.skeptic.graph.GraphLimits;
import dev.joao.skeptic.index.entry.EntryPointCheck;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobsModule;
import dev.joao.skeptic.overlay.read.OverlaySurface;
import dev.joao.skeptic.overlay.read.OverlaySurfaces;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * A PR in memory for the analyse handler: {@code Hello#greet()} calls a new {@code Hello#wave()} at the head, and
 * {@code greet} is the REST entry point {@code GET /hello}. The index of both sides is in {@link InMemoryCodeFacts},
 * their readiness set by hand, and the stages and plans in a real {@code skeptic.db}.
 */
final class AnalyseHarness implements AutoCloseable {
    static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");
    static final PrNumber PR = PrNumber.of(101);
    static final String HELLO = "src/io/x/Hello.java";
    static final String GENERATED = "src/io/x/Gen.java";
    static final String GREET = "io.x.Hello#greet()";
    static final String HELPER = "io.x.Hello#helper()";
    static final String WAVE = "io.x.Hello#wave()";

    static final String BASE_SOURCE = """
            package io.x;

            class Hello {
                void greet() {
                    helper();
                }

                void helper() {}
            }
            """;

    static final String HEAD_SOURCE = """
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

    final TestDatabase db = TestDatabase.create(JobsModule.SCHEMA, WorkflowsModule.SCHEMA);
    final MutableClock clock = new MutableClock(NOW);
    final RecordingJobEvents events = new RecordingJobEvents(clock);
    final InMemoryGit git = InMemoryGit.of(RepoSpec.builder()
            .commit("base", List.of(), Map.of(HELLO, BASE_SOURCE, "README.md", "hello\n"))
            .change("head", "base", Map.of(HELLO, HEAD_SOURCE, "README.md", "hello again\n"))
            .change("next", "head", Map.of("README.md", "hello once more\n"))
            // The head plus a Java file the index skipped: its symbols are unknown
            .change("skipped", "head", Map.of(GENERATED, "package io.x;\n\nclass Gen {\n    void make() {}\n}\n"))
            .build());
    final CommitSha base = git.sha("base");
    final CommitSha head = git.sha("head");
    final InMemoryCodeFacts code = new InMemoryCodeFacts();
    final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    final InMemoryFindings findings = new InMemoryFindings(git, git, new UlidGenerator(clock, new Random(3)));
    final InMemoryFactsStore facts = new InMemoryFactsStore();
    final Map<JobId, Job> jobs = new ConcurrentHashMap<>();
    final Map<CommitSha, IndexReadiness.Side> sides = new ConcurrentHashMap<>();
    final List<CommitSha> requested = new ArrayList<>();
    final List<String> ran = new ArrayList<>();
    Optional<OverlayQuery> overlay = Optional.empty();
    Optional<List<OverlaySurface>> surfaces = Optional.empty();
    Optional<EntryPointCheck> schemaCheck = Optional.empty();
    private int nextJob;

    AnalyseHarness() {
        EntryPointFact rest = new EntryPointFact(
                dev.joao.skeptic.core.model.SymbolId.of(GREET),
                EntryPointKind.REST,
                "GET /hello",
                false,
                Map.of("verb", "GET", "path", "/hello", "at", HELLO + ":4"));
        code.at(base)
                .type("io.x.Hello", HELLO, 3, 9)
                .method(GREET, HELLO, 4, 6)
                .method(HELPER, HELLO, 8, 8)
                .call(GREET, HELPER, HELLO, 5)
                .entryPoint(rest);
        for (CommitSha at : List.of(head, git.sha("skipped"))) {
            code.at(at)
                    .type("io.x.Hello", HELLO, 3, 12)
                    .method(GREET, HELLO, 4, 7)
                    .method(HELPER, HELLO, 9, 9)
                    .method(WAVE, HELLO, 11, 11)
                    .call(GREET, HELPER, HELLO, 5)
                    .call(GREET, WAVE, HELLO, 6)
                    .entryPoint(rest);
        }
        code.at(git.sha("skipped")).skippedUnits(1);
        ready(git.sha("skipped"));
        ready(base);
        ready(head);
        snapshot(head);
    }

    void snapshot(CommitSha at) {
        snapshots.save(new PrSnapshot(
                PR,
                "Wave",
                "author",
                "https://example/pull/101",
                "master",
                at,
                base,
                base,
                clock.instant(),
                new PrContext(
                        PR, "Wave", "author", "", "OPEN", "master", base, List.of(), List.of(), List.of(), List.of())));
    }

    void ready(CommitSha commit) {
        sides.put(
                commit,
                new IndexReadiness.Side(commit, IndexReadiness.State.READY, IndexAvailability.READY, false, "indexed"));
    }

    void failed(CommitSha commit) {
        sides.put(
                commit,
                new IndexReadiness.Side(
                        commit, IndexReadiness.State.UNAVAILABLE, IndexAvailability.FAILED, false, "its index failed"));
    }

    void pending(CommitSha commit, IndexAvailability availability, boolean queued) {
        sides.put(
                commit,
                new IndexReadiness.Side(
                        commit, IndexReadiness.State.PENDING, availability, queued, "it is being indexed"));
    }

    /**
     * The index as the analysers see it: a side set failed or pending has that status, as the index store gives it,
     * whatever {@link #code} holds.
     */
    CodeFacts indexed() {
        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                if (method.getName().equals("status") && args.length == 1) {
                    CommitSha commit = (CommitSha) args[0];
                    IndexReadiness.Side side = readiness().of(commit);
                    return switch (side.availability()) {
                        case READY -> code.status(commit);
                        case NOT_INDEXED -> Optional.empty();
                        case INDEXING ->
                            Optional.of(new IndexStatus(commit, IndexStatus.State.INDEXING, 0, 0, Map.of()));
                        case FAILED -> Optional.of(new IndexStatus(commit, IndexStatus.State.FAILED, 0, 0, Map.of()));
                    };
                }
                if (method.getName().equals("snapshot") && args.length == 1) {
                    @SuppressWarnings("unchecked")
                    Function<CodeFacts, Object> query = (Function<CodeFacts, Object>) args[0];
                    return query.apply((CodeFacts) proxy);
                }
                try {
                    return method.invoke(code, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            }
        };
        return (CodeFacts)
                Proxy.newProxyInstance(CodeFacts.class.getClassLoader(), new Class<?>[] {CodeFacts.class}, handler);
    }

    IndexReadiness readiness() {
        return new IndexReadiness() {
            @Override
            public Side of(CommitSha commit) {
                return sides.getOrDefault(
                        commit,
                        new Side(commit, State.PENDING, IndexAvailability.NOT_INDEXED, false, "it is not indexed"));
            }

            @Override
            public void request(CommitSha commit, JobPriority priority) {
                requested.add(commit);
            }
        };
    }

    AnalyseHandler handler() {
        return handler(AnalyseHandler.StageListener.NONE);
    }

    /** A handler that records each stage it runs, then tells {@code listener}. */
    AnalyseHandler handler(AnalyseHandler.StageListener listener) {
        Optional<OverlaySurfaces> overlaySurfaces = surfaces.map(list -> () -> list);
        return new AnalyseHandler(
                new AnalyseHandler.Ports(
                        id -> Optional.ofNullable(jobs.get(id)),
                        snapshots,
                        git,
                        git,
                        readiness(),
                        indexed(),
                        new GraphCodeIntel(indexed(), GraphLimits.DEFAULT),
                        findings,
                        facts,
                        FactsBuilder.tier1(findings, clock),
                        Optional.empty(),
                        overlay,
                        overlaySurfaces,
                        commit -> schemaCheck,
                        db.dataSource(),
                        events,
                        clock),
                stage -> {
                    ran.add(stage);
                    listener.running(stage);
                });
    }

    StoredPlans plans() {
        return StoredPlans.sqlite(db.dataSource());
    }

    /** A running analyse job of the PR at {@code at}, or with no head when empty. */
    JobId job(Optional<CommitSha> at) {
        return job(JobType.ANALYSE, OptionalInt.of(PR.value()), at.map(CommitSha::hex), "{}");
    }

    JobId job(CommitSha at) {
        return job(Optional.of(at));
    }

    JobId job(JobType type, OptionalInt pr, Optional<String> at, String params) {
        nextJob++;
        JobId id = JobId.of(String.format("01JDXANA%018d", nextJob));
        jobs.put(
                id,
                new Job(
                        id,
                        type,
                        pr,
                        at,
                        params,
                        "",
                        JobStatus.RUNNING,
                        JobPriority.POLLER,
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
                        NOW,
                        Optional.of(NOW),
                        Optional.empty(),
                        Optional.empty()));
        return id;
    }

    static RepoPath path(String value) {
        return RepoPath.of(value);
    }

    @Override
    public void close() {
        db.close();
    }
}
