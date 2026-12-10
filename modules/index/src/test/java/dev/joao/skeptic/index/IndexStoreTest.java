package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The commit lifecycle and what readers see of commits that are not ready. */
class IndexStoreTest {

    private static final CommitSha A = IndexFixture.sha('a');
    private static final CommitSha B = IndexFixture.sha('b');
    private static final CommitSha C = IndexFixture.sha('c');
    private static final Map<String, String> SOURCE = Map.of("p/Q.java", "package p; class Q { void m() {} }");

    @TempDir
    Path temp;

    private IndexFixture fixture;
    private IndexStore store;

    @BeforeEach
    void open() {
        fixture = new IndexFixture(temp);
        store = fixture.store();
    }

    @AfterEach
    void close() {
        fixture.close();
    }

    private long rows(String table) {
        return fixture.database
                .jdbc()
                .sql("SELECT count(*) FROM " + table)
                .query(Long.class)
                .single();
    }

    @Test
    void anIndexingCommitHasAStatusButNoFacts() {
        Instant start = Instant.parse("2026-12-08T10:00:00Z");
        store.begin(A, start);

        assertThat(fixture.facts().status(A)).hasValueSatisfying(s -> {
            assertThat(s.state()).isEqualTo(IndexStatus.State.INDEXING);
            assertThat(s.files()).isZero();
        });
        assertThat(store.report(A)).hasValueSatisfying(r -> {
            assertThat(r.startedAt()).isEqualTo(start);
            assertThat(r.finishedAt()).isEmpty();
            assertThat(r.duration()).isEmpty();
            assertThat(r.heapPeakBytes()).isEmpty();
        });
        assertThat(fixture.facts().entryPoints(A)).isEmpty();
        try (Stream<SymbolFact> symbols = fixture.facts().symbols(A)) {
            assertThat(symbols).isEmpty();
        }
    }

    @Test
    void readyRecordsTheRunFigures() {
        Instant start = Instant.parse("2026-12-08T10:00:00Z");
        long id = store.begin(A, start);
        store.ready(
                id,
                new IndexStore.Completion(
                        12,
                        3,
                        0.9975,
                        400,
                        Map.of("java.lang", 2, "(unknown)", 5),
                        List.of("g:a (sha256 x)"),
                        7,
                        Optional.of("a note"),
                        OptionalLong.of(1_234_567L),
                        2),
                start.plusSeconds(21));

        IndexReport report = store.report(A).orElseThrow();
        assertThat(report.state()).isEqualTo(IndexStatus.State.READY);
        assertThat(report.files()).isEqualTo(12);
        assertThat(report.generatedFiles()).isEqualTo(3);
        assertThat(report.resolutionRate()).isEqualTo(0.9975);
        assertThat(report.callSites()).isEqualTo(400);
        assertThat(report.unresolvedTypes()).containsExactlyInAnyOrderEntriesOf(Map.of("java.lang", 2, "(unknown)", 5));
        assertThat(report.missingArtifacts()).containsExactly("g:a (sha256 x)");
        assertThat(report.compileErrors()).isEqualTo(7);
        assertThat(report.error()).contains("a note");
        assertThat(report.duration()).contains(Duration.ofSeconds(21));
        assertThat(report.finishedAt()).contains(start.plusSeconds(21));
        assertThat(report.heapPeakBytes()).hasValue(1_234_567L);
        assertThat(report.skippedUnits()).isEqualTo(2);
        assertThat(report.run()).isEqualTo(id);
        assertThat(report.status())
                .isEqualTo(new IndexStatus(A, IndexStatus.State.READY, 12, 0.9975, report.unresolvedTypes(), 2, id));
    }

    /**
     * Wave UXa review, F22-2: a busy {@code index.db} at the start of a store transaction surfaces as a Spring
     * exception whose text has no {@code SQLITE_BUSY}, so the run failed for good. The failure is told from the cause
     * chain and stored as {@link IndexStore#BUSY}, which a scheduler indexes again.
     */
    @Test
    void aBusyIndexDbAnywhereInTheCauseChainIsOnlyStopped() {
        Exception busy = new org.springframework.transaction.CannotCreateTransactionException(
                "Could not open JDBC Connection for transaction",
                new java.sql.SQLException("The database file is locked", "", 5));
        Exception locked = new IllegalStateException(
                "store failed", new RuntimeException("x", new java.sql.SQLException("[SQLITE_BUSY] locked")));
        Exception other = new IllegalStateException("disk full", new java.sql.SQLException("disk I/O error", "", 10));

        assertThat(JavaIndexer.failure(busy)).isEqualTo(IndexStore.BUSY);
        assertThat(JavaIndexer.failure(locked)).isEqualTo(IndexStore.BUSY);
        assertThat(JavaIndexer.failure(other)).isEqualTo("IllegalStateException: disk full");

        long run = store.begin(B, Instant.EPOCH);
        store.failed(run, JavaIndexer.failure(busy), Instant.EPOCH.plusSeconds(1));
        assertThat(IndexStore.onlyStopped(store.run(run).orElseThrow())).isTrue();
        long disk = store.begin(B, Instant.EPOCH.plusSeconds(2));
        store.failed(disk, JavaIndexer.failure(other), Instant.EPOCH.plusSeconds(3));
        assertThat(IndexStore.onlyStopped(store.run(disk).orElseThrow())).isFalse();
    }

    @Test
    void failIndexingKeepsTheReasonGivenAndSaysWhichRunsWereOnlyStopped() {
        long cancelled = store.begin(B, Instant.EPOCH);

        assertThat(store.failIndexing(IndexStore.CANCELLED, Instant.EPOCH.plusSeconds(1)))
                .isEqualTo(1);

        IndexReport report = store.run(cancelled).orElseThrow();
        assertThat(report.state()).isEqualTo(IndexStatus.State.FAILED);
        assertThat(report.error()).contains("cancelled");
        assertThat(IndexStore.onlyStopped(report)).isTrue();
        long timedOut = store.begin(B, Instant.EPOCH.plusSeconds(2));
        store.failed(timedOut, "ran longer than PT15M", Instant.EPOCH.plusSeconds(3));
        assertThat(IndexStore.onlyStopped(store.run(timedOut).orElseThrow())).isFalse();
        long busy = store.begin(B, Instant.EPOCH.plusSeconds(4));
        store.failed(busy, "[SQLITE_BUSY] The database file is locked (database is locked)", Instant.EPOCH);
        assertThat(IndexStore.onlyStopped(store.run(busy).orElseThrow())).isTrue();
        store.begin(B, Instant.EPOCH.plusSeconds(5));
        store.failInterrupted(Instant.EPOCH.plusSeconds(6));
        assertThat(IndexStore.onlyStopped(store.report(B).orElseThrow())).isTrue();
    }

    @Test
    void failInterruptedMarksLeftoverRunsFailedAndDropsTheirRows() {
        fixture.index(A, SOURCE);
        long id = store.begin(B, Instant.EPOCH);
        fixture.database
                .jdbc()
                .sql("INSERT INTO name (commit_id, id, value) VALUES (?, 1, 'x')")
                .param(id)
                .update();

        assertThat(store.failInterrupted(Instant.EPOCH.plusSeconds(5))).isEqualTo(1);

        assertThat(store.report(B)).hasValueSatisfying(r -> {
            assertThat(r.state()).isEqualTo(IndexStatus.State.FAILED);
            assertThat(r.error()).contains("interrupted");
        });
        assertThat(store.report(A).orElseThrow().state()).isEqualTo(IndexStatus.State.READY);
        assertThat(fixture.database
                        .jdbc()
                        .sql("SELECT count(*) FROM name WHERE commit_id = ?")
                        .param(id)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(store.failInterrupted(Instant.EPOCH)).isZero();
    }

    @Test
    void pruneKeepsOnlyTheNamedCommits() {
        fixture.index(A, SOURCE);
        fixture.index(B, SOURCE);
        fixture.index(C, SOURCE);
        long perCommit = rows("symbol") / 3;

        assertThat(store.prune(Set.of(B))).containsExactly(A, C);

        assertThat(store.commits()).containsExactly(B);
        assertThat(fixture.facts().status(A)).isEmpty();
        assertThat(fixture.facts().symbol(B, SymbolId.of("p.Q#m()"))).isPresent();
        assertThat(rows("symbol")).isEqualTo(perCommit);
        for (String table : List.of("name", "file", "reference")) {
            assertThat(fixture.database
                            .jdbc()
                            .sql("SELECT count(DISTINCT commit_id) FROM " + table)
                            .query(Long.class)
                            .single())
                    .as(table)
                    .isLessThanOrEqualTo(1);
        }
        assertThat(store.prune(Set.of(B, C))).isEmpty();
    }

    @Test
    void pruneNeverTouchesACommitThatIsIndexing() {
        fixture.index(A, SOURCE);
        long id = store.begin(B, Instant.EPOCH);
        fixture.database
                .jdbc()
                .sql("INSERT INTO name (commit_id, id, value) VALUES (?, 1, 'x')")
                .param(id)
                .update();

        assertThat(store.prune(Set.of())).containsExactly(A);

        assertThat(store.commits()).containsExactly(B);
        assertThat(rows("name")).isEqualTo(1);
        store.ready(id, completion(), Instant.EPOCH.plusSeconds(1));
        assertThat(store.report(B).orElseThrow().state()).isEqualTo(IndexStatus.State.READY);
    }

    @Test
    void readyAndFailedTolerateARowDeletedUnderThem() {
        long id = store.begin(A, Instant.EPOCH);
        fixture.database
                .jdbc()
                .sql("INSERT INTO name (commit_id, id, value) VALUES (?, 1, 'x')")
                .param(id)
                .update();
        fixture.database.jdbc().sql("DELETE FROM commit_index").update();

        store.ready(id, completion(), Instant.EPOCH.plusSeconds(1));
        store.failed(id, "late", Instant.EPOCH.plusSeconds(1));

        assertThat(store.report(A)).isEmpty();
        assertThat(rows("name")).as("the orphan rows go").isZero();
    }

    /**
     * A child whose run the app already failed (a timeout, a cancel, a parent gone) may still finish its writes. Its
     * run stays failed, the commit's earlier ready run stays, and the late rows go (wave M3 review, IndexStore.ready).
     */
    @Test
    void aRunFailedWhileItIndexedIsNeverMarkedReady() {
        fixture.index(A, SOURCE);
        long late = store.begin(A, Instant.EPOCH.plusSeconds(10));
        store.failed(late, "timed out", Instant.EPOCH.plusSeconds(11));
        fixture.database
                .jdbc()
                .sql("INSERT INTO name (commit_id, id, value) VALUES (?, 1, 'late')")
                .param(late)
                .update();

        store.ready(late, completion(), Instant.EPOCH.plusSeconds(12));

        assertThat(store.run(late).orElseThrow().state()).isEqualTo(IndexStatus.State.FAILED);
        assertThat(store.run(late).orElseThrow().error()).contains("timed out");
        assertThat(fixture.facts().symbol(A, SymbolId.of("p.Q#m()")))
                .as("the earlier ready run is kept")
                .isPresent();
        assertThat(fixture.database
                        .jdbc()
                        .sql("SELECT count(*) FROM name WHERE commit_id = ?")
                        .param(late)
                        .query(Long.class)
                        .single())
                .as("the late rows go")
                .isZero();
    }

    @Test
    void aReadyRunMarkedReadyAgainKeepsItsFacts() {
        fixture.index(A, SOURCE);
        long id = store.report(A).orElseThrow().run();

        store.ready(id, completion(), Instant.EPOCH.plusSeconds(30));

        assertThat(fixture.facts().symbol(A, SymbolId.of("p.Q#m()"))).isPresent();
    }

    @Test
    void rowIdsAreNeverReused() {
        long first = store.begin(A, Instant.EPOCH);
        store.prune(Set.of());
        store.failed(first, "stopped", Instant.EPOCH);
        store.prune(Set.of());
        long second = store.begin(B, Instant.EPOCH);
        assertThat(second).isGreaterThan(first);
    }

    @Test
    void aReindexReplacesTheReadyCommitOnlyWhenItIsReady() {
        fixture.index(A, SOURCE);
        long id = store.begin(A, Instant.EPOCH.plusSeconds(10));

        // The earlier facts stay readable while the new run indexes
        assertThat(fixture.facts().status(A))
                .hasValueSatisfying(s -> assertThat(s.state()).isEqualTo(IndexStatus.State.READY));
        assertThat(fixture.facts().symbol(A, SymbolId.of("p.Q#m()"))).isPresent();

        store.failed(id, "boom", Instant.EPOCH.plusSeconds(11));

        assertThat(fixture.facts().status(A))
                .hasValueSatisfying(s -> assertThat(s.state()).isEqualTo(IndexStatus.State.READY));
        assertThat(fixture.facts().symbol(A, SymbolId.of("p.Q#m()"))).isPresent();
        assertThat(store.commits()).containsExactly(A);

        long again = store.begin(A, Instant.EPOCH.plusSeconds(20));
        store.ready(again, completion(), Instant.EPOCH.plusSeconds(21));
        assertThat(fixture.facts().symbol(A, SymbolId.of("p.Q#m()")))
                .as("the new run has no rows")
                .isEmpty();
        assertThat(store.report(A).orElseThrow().files()).isEqualTo(4);
        assertThat(fixture.database
                        .jdbc()
                        .sql("SELECT count(*) FROM commit_index")
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(rows("symbol")).isZero();
    }

    @Test
    void aFailedReindexOfAGoodCommitKeepsItsFactsThroughTheIndexer() {
        fixture.index(A, SOURCE);
        Path bad = fixture.tree("bad", Map.of("maven_install.json", "{not json", "p/Q.java", "package p; class Q {}"));
        IndexReport report = fixture.indexer(
                        new IndexerConfig(
                                temp.resolve("work"),
                                Optional.of(temp.resolve("cache")),
                                Optional.empty(),
                                IndexerConfig.runningJavac(),
                                "21",
                                Duration.ofMinutes(5)),
                        new dev.joao.skeptic.core.testing.ScriptedProcessRunner())
                .index(A, bad);

        assertThat(report.state()).isEqualTo(IndexStatus.State.FAILED);
        assertThat(report.error()).hasValueSatisfying(e -> assertThat(e).contains("Malformed"));
        assertThat(fixture.facts().status(A))
                .hasValueSatisfying(s -> assertThat(s.state()).isEqualTo(IndexStatus.State.READY));
        assertThat(fixture.facts().symbol(A, SymbolId.of("p.Q#m()"))).isPresent();
    }

    private static IndexStore.Completion completion() {
        return new IndexStore.Completion(4, 0, 1.0, 0, Map.of(), List.of(), 0, Optional.empty(), OptionalLong.empty());
    }

    @Test
    void compileErrorsAreListedByPathAndLine() {
        fixture.index(
                A,
                Map.of(
                        "z/Z.java", "package z; class Z { void m() { nope(); } }",
                        "a/Y.java", "package a;\nclass Y {\n  Missing m;\n}"));
        List<CompileError> errors = store.compileErrors(A, 10);
        assertThat(errors)
                .extracting(e -> e.path().value(), CompileError::line)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("a/Y.java", 3),
                        org.assertj.core.groups.Tuple.tuple("z/Z.java", 1));
        assertThat(errors.getFirst().message()).contains("Missing");
        assertThat(store.compileErrors(A, 1)).hasSize(1);
        assertThat(store.compileErrors(B, 10)).isEmpty();
    }

    @Test
    void compileErrorsOfOnePathAreReadByPath() {
        fixture.index(
                A,
                Map.of(
                        "z/Z.java", "package z; class Z { void m() { nope(); } }",
                        "a/Y.java", "package a;\nclass Y {\n  Missing m;\n  Gone g;\n}"));

        assertThat(store.compileErrors(A, Optional.of(RepoPath.of("z/Z.java")), 1))
                .as("a file late in the order is read however many errors come before it")
                .extracting(e -> e.path().value(), CompileError::line)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("z/Z.java", 1));
        assertThat(store.compileErrors(A, Optional.of(RepoPath.of("a/Y.java")), 10))
                .extracting(CompileError::line)
                .containsExactly(3, 4);
        assertThat(store.compileErrors(A, Optional.of(RepoPath.of("a/Y.java")), 1))
                .hasSize(1);
        assertThat(store.compileErrors(A, Optional.of(RepoPath.of("none/N.java")), 10))
                .isEmpty();
        assertThat(store.compileErrors(A, Optional.empty(), 10)).isEqualTo(store.compileErrors(A, 10));
    }

    @Test
    void aReindexNamesANewRunInTheStatus() {
        fixture.index(A, SOURCE);
        long first = fixture.facts().status(A).orElseThrow().run();

        fixture.index(A, SOURCE);
        IndexStatus second = fixture.facts().status(A).orElseThrow();

        assertThat(first).isPositive();
        assertThat(second.run()).isGreaterThan(first);
    }

    @Test
    void bulkStreamsPageWithoutHoldingTheConnection() {
        StringBuilder big = new StringBuilder("package big;\nclass Big {\n");
        for (int i = 0; i < SqliteCodeFacts.PAGE * 2 + 5; i++) {
            big.append("    int f").append(i).append(";\n");
        }
        big.append("}\n");
        fixture.index(A, Map.of("big/Big.java", big.toString()));
        fixture.index(B, SOURCE);
        SqliteCodeFacts facts = fixture.facts();

        List<SymbolId> seen = new ArrayList<>();
        try (Stream<SymbolFact> symbols = facts.symbols(A)) {
            // Another query on the single connection between elements must not block
            symbols.forEach(s -> {
                seen.add(s.id());
                assertThat(facts.symbol(A, s.id())).isPresent();
            });
        }
        assertThat(seen).hasSize(SqliteCodeFacts.PAGE * 2 + 6).doesNotHaveDuplicates();
        assertThat(seen).allMatch(id -> id.value().startsWith("big."));
        try (Stream<SymbolFact> symbols = facts.symbols(B)) {
            assertThat(symbols.map(SymbolFact::id)).containsExactly(SymbolId.of("p.Q"), SymbolId.of("p.Q#m()"));
        }
    }

    @Test
    void searchRanksExactThenPrefixThenContainedNames() {
        fixture.index(A, Map.of("s/S.java", """
                package s;
                class S {
                    void helperTwo() {}
                    void helper() {}
                    void theHelper() {}
                    void unrelated() {}
                }
                """));
        assertThat(fixture.facts().search(A, "Helper", 10))
                .extracting(f -> f.id().value())
                .containsExactly("s.S#helper()", "s.S#helperTwo()", "s.S#theHelper()");
        assertThat(fixture.facts().search(A, "helper", 1)).hasSize(1);
        assertThat(fixture.facts().search(A, "helper", 0)).isEmpty();
        // Ids match too, so a package or type finds its members
        assertThat(fixture.facts().search(A, "s.s#", 10)).hasSize(4);
    }

    @Test
    void positionsAreInnermostFirst() {
        fixture.index(A, Map.of("n/N.java", """
                package n;
                class N {
                    String m(String s) { return s.trim().toUpperCase(); }
                }
                """));
        RepoPath path = RepoPath.of("n/N.java");
        // "trim" starts at column 35, inside the toUpperCase call's receiver. Calls are positioned at their name
        assertThat(fixture.facts().referenceAt(A, path, 3, 34)).isEmpty();
        assertThat(fixture.facts().referenceAt(A, path, 3, 35))
                .hasValueSatisfying(r -> assertThat(r.target().value()).isEqualTo("java.lang.String#trim()"));
        assertThat(fixture.facts().referenceAt(A, path, 3, 52))
                .hasValueSatisfying(r -> assertThat(r.target().value()).isEqualTo("java.lang.String#toUpperCase()"));
        assertThat(fixture.facts().referenceAt(A, path, 3, 5))
                .hasValueSatisfying(r -> assertThat(r.kind()).isEqualTo(ReferenceKind.TYPE_USE));
        assertThat(fixture.facts().referenceAt(A, path, 3, 4)).isEmpty();
        assertThat(fixture.facts().symbolAt(A, path, 3, 5)).contains(SymbolId.of("n.N#m(java.lang.String)"));
        assertThat(fixture.facts().symbolAt(A, path, 4, 1)).contains(SymbolId.of("n.N"));
        assertThat(fixture.facts().symbolAt(A, path, 4, 2)).isEmpty();
        assertThat(fixture.facts().symbolsIn(A, path))
                .extracting(f -> f.id().value())
                .containsExactly("n.N", "n.N#m(java.lang.String)");
        assertThat(fixture.facts().referencesIn(A, RepoPath.of("no/Such.java"))).isEmpty();
    }
}
