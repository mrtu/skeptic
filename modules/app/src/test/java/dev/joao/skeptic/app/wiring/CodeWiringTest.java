package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.wiring.IndexWiring.IndexDatabase;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.CompileErrorSource;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.Hover;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import dev.joao.skeptic.graph.GraphCodeIntel;
import dev.joao.skeptic.graph.GraphLimits;
import dev.joao.skeptic.index.IndexReport;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.index.IndexerConfig;
import dev.joao.skeptic.index.JavaIndexer;
import dev.joao.skeptic.index.SqliteCodeFacts;
import dev.joao.skeptic.workflows.index.IndexHandler;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * {@code CodeWiring} reads {@code IndexWiring}'s {@code index.db}, and its beans answer for what the index job writes
 * there: {@code fixtures/minispring} indexed through the database's write pool is read back through its query pool.
 * The index job is switched off here, so the database opens without it, as it does in the app.
 */
class CodeWiringTest {

    private static final CommitSha MINISPRING = CommitSha.of("a".repeat(40));
    private static final CommitSha BROKEN = CommitSha.of("b".repeat(40));
    private static final String GET_EXPERIMENT = "io.example.polymon.handlers.graphql.ExperimentHandler#getExperiment("
            + "io.example.polymon.handlers.graphql.DataFetcherContext)";

    @TempDir
    Path temp;

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SkepticProperties.class)
    static class Base {}

    private ApplicationContextRunner context() {
        return new ApplicationContextRunner()
                .withUserConfiguration(Base.class, IndexWiring.class, CodeWiring.class)
                .withPropertyValues(
                        "skeptic.data-dir=" + temp.resolve("data"),
                        "skeptic.run-root=" + temp.resolve("runs"),
                        "skeptic.skill-dir=" + temp.resolve("skill"),
                        "skeptic.corpus-dir=" + temp.resolve("corpus"),
                        "skeptic.netspring-clone=" + temp.resolve("netspring"),
                        "skeptic.cost-cap=5",
                        "skeptic.index.enabled=false",
                        "skeptic.security.content-security-policy=default-src 'self'");
    }

    @Test
    void buildsTheCodeBeansOverIndexDbInTheDataDirectoryWithoutTheIndexJob() {
        context().run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(CodeFacts.class)).isInstanceOf(SqliteCodeFacts.class);
            assertThat(ctx.getBean(CodeIntel.class)).isInstanceOf(GraphCodeIntel.class);
            assertThat(ctx.getBean(GraphLimits.class)).isEqualTo(GraphLimits.DEFAULT);
            assertThat(ctx)
                    .hasSingleBean(IndexDatabase.class)
                    .hasSingleBean(CompileErrorSource.class)
                    .doesNotHaveBean(IndexStore.class)
                    .doesNotHaveBean(javax.sql.DataSource.class)
                    .doesNotHaveBean(IndexHandler.class);
            IndexDatabase database = ctx.getBean(IndexDatabase.class);
            assertThat(database.file()).isEqualTo(temp.resolve("data/index.db").toAbsolutePath());
            assertThat(database.file()).isRegularFile();
            assertThat(database.reads()).isNotSameAs(database.dataSource());
            assertThat(ctx.getBean(CodeFacts.class).status(MINISPRING)).isEmpty();
        });
    }

    @Test
    void theQueryBeansReadWhatTheIndexJobWrote() {
        Path repoRoot = GitHubFixture.repoRoot();
        context().run(ctx -> {
            IndexDatabase database = ctx.getBean(IndexDatabase.class);
            IndexReport report = indexer(database).index(MINISPRING, repoRoot.resolve("fixtures/minispring"));
            assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);

            CodeFacts facts = ctx.getBean(CodeFacts.class);
            assertThat(facts.status(MINISPRING))
                    .get()
                    .extracting(IndexStatus::state)
                    .isEqualTo(IndexStatus.State.READY);
            assertThat(new IndexStore(database.dataSource()).report(MINISPRING)).isPresent();
            SymbolId handler = SymbolId.of(GET_EXPERIMENT);
            assertThat(facts.symbol(MINISPRING, handler)).isPresent();
            CodeIntel intel = ctx.getBean(CodeIntel.class);
            assertThat(intel.callers(MINISPRING, handler, 1))
                    .as("bound as a data fetcher by method reference")
                    .anySatisfy(site -> assertThat(site.caller().value()).contains("#updateWiring("));
            SymbolId main = SymbolId.of("io.example.polymon.Main#main(java.lang.String[])");
            List<EntryPath> paths = intel.pathsToEntryPoints(MINISPRING, main, 8);
            assertThat(paths)
                    .as("a process entry point is its own path")
                    .anySatisfy(p -> assertThat(p.entryPoint().symbol()).isEqualTo(main));
            assertThat(ctx.getBean(CompileErrorSource.class).errors(MINISPRING, Optional.empty(), 10))
                    .isEmpty();
        });
    }

    @Test
    void compileErrorsComeFromTheIndexStore() throws IOException {
        Path tree = temp.resolve("broken");
        Files.createDirectories(tree.resolve("src/b"));
        Files.writeString(
                tree.resolve("src/b/Broken.java"),
                "package b;\n\nclass Broken {\n    int m() {\n        return \"not an int\";\n    }\n}\n");
        context().run(ctx -> {
            IndexReport report = indexer(ctx.getBean(IndexDatabase.class)).index(BROKEN, tree);
            assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);

            CompileErrorSource errors = ctx.getBean(CompileErrorSource.class);
            assertThat(errors.errors(BROKEN, Optional.empty(), 10))
                    .singleElement()
                    .satisfies(e -> {
                        assertThat(e.path()).isEqualTo(RepoPath.of("src/b/Broken.java"));
                        assertThat(e.line()).isEqualTo(5);
                        assertThat(e.message()).isNotBlank();
                    });
            assertThat(errors.errors(MINISPRING, Optional.empty(), 10)).isEmpty();
        });
    }

    /**
     * FIX-18 M3-4: a path reads that file's errors, so a file late in the order is answered whatever the limit and
     * however many errors the files before it have.
     */
    @Test
    void compileErrorsOfAPathAreReadByPath() throws IOException {
        Path tree = temp.resolve("broken-twice");
        Files.createDirectories(tree.resolve("src/a"));
        Files.createDirectories(tree.resolve("src/b"));
        Files.writeString(
                tree.resolve("src/a/First.java"),
                "package a;\n\nclass First {\n    int m() {\n        return \"one\";\n    }\n\n"
                        + "    int n() {\n        return \"two\";\n    }\n}\n");
        Files.writeString(
                tree.resolve("src/b/Broken.java"),
                "package b;\n\nclass Broken {\n    int m() {\n        return \"not an int\";\n    }\n}\n");
        context().run(ctx -> {
            IndexReport report = indexer(ctx.getBean(IndexDatabase.class)).index(BROKEN, tree);
            assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
            CompileErrorSource errors = CodeWiring.compileErrors(
                    new IndexStore(ctx.getBean(IndexDatabase.class).reads()));

            assertThat(errors.errors(BROKEN, Optional.empty(), 1))
                    .singleElement()
                    .extracting(CompileErrorSource.CompileError::path)
                    .isEqualTo(RepoPath.of("src/a/First.java"));
            assertThat(errors.errors(BROKEN, Optional.of(RepoPath.of("src/b/Broken.java")), 1))
                    .singleElement()
                    .satisfies(e -> {
                        assertThat(e.path()).isEqualTo(RepoPath.of("src/b/Broken.java"));
                        assertThat(e.line()).isEqualTo(5);
                    });
            assertThat(errors.errors(BROKEN, Optional.of(RepoPath.of("src/a/First.java")), 10))
                    .hasSize(2)
                    .allSatisfy(e -> assertThat(e.path()).isEqualTo(RepoPath.of("src/a/First.java")));
            assertThat(errors.errors(BROKEN, Optional.of(RepoPath.of("src/c/None.java")), 10))
                    .isEmpty();
        });
    }

    @Test
    void theDatabaseIsReopenedWithItsFacts() {
        Path file = temp.resolve("again").resolve("index.db");
        try (IndexDatabase database = IndexDatabase.open(file)) {
            IndexStore store = new IndexStore(database.dataSource());
            store.failed(store.begin(BROKEN, Instant.EPOCH), "boom", Instant.EPOCH);
        }
        IndexDatabase database = IndexDatabase.open(file);
        assertThat(new SqliteCodeFacts(database.reads()).status(BROKEN))
                .get()
                .extracting(IndexStatus::state)
                .isEqualTo(IndexStatus.State.FAILED);
        assertThat(((HikariDataSource) database.dataSource()).isClosed()).isFalse();
        assertThat(((HikariDataSource) database.reads()).isClosed()).isFalse();
        database.close();
        assertThat(((HikariDataSource) database.dataSource()).isClosed()).isTrue();
        assertThat(((HikariDataSource) database.reads()).isClosed()).isTrue();
    }

    /**
     * A hover answers while an agent's long search holds its snapshot (APP4-1): the query pool has several
     * connections, so one held for a whole query leaves the others free. On a pool of one the hover waited 30 s and
     * failed.
     */
    @Test
    void aHoverAnswersWhileALongSearchHoldsASnapshot() {
        Path repoRoot = GitHubFixture.repoRoot();
        context().run(ctx -> {
            IndexDatabase database = ctx.getBean(IndexDatabase.class);
            indexer(database).index(MINISPRING, repoRoot.resolve("fixtures/minispring"));
            CodeFacts facts = ctx.getBean(CodeFacts.class);
            CodeIntel intel = ctx.getBean(CodeIntel.class);
            SymbolFact handler =
                    facts.symbol(MINISPRING, SymbolId.of(GET_EXPERIMENT)).orElseThrow();
            CountDownLatch holding = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CompletableFuture<Integer> longSearch = CompletableFuture.supplyAsync(() -> facts.snapshot(f -> {
                int found = intel.reading(f)
                        .searchCallers(MINISPRING, handler.id(), 3)
                        .sites()
                        .size();
                holding.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return found;
            }));
            try {
                assertThat(holding.await(20, TimeUnit.SECONDS)).isTrue();
                long start = System.nanoTime();

                Optional<Hover> hover = intel.hover(
                        MINISPRING,
                        handler.location().path(),
                        handler.namePosition().line(),
                        handler.namePosition().column());

                assertThat(hover).map(h -> h.symbol().id()).contains(handler.id());
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
            } finally {
                release.countDown();
            }
            assertThat(longSearch.get(20, TimeUnit.SECONDS)).isPositive();
        });
    }

    @Test
    void theReadPoolIsSizedAndTimedByTheIndexProperties() {
        context()
                .withPropertyValues("skeptic.index.readers=3", "skeptic.index.read-timeout=750ms")
                .run(ctx -> {
                    HikariDataSource reads =
                            (HikariDataSource) ctx.getBean(IndexDatabase.class).reads();
                    assertThat(reads.getMaximumPoolSize()).isEqualTo(3);
                    assertThat(reads.getConnectionTimeout()).isEqualTo(750);
                });
        context().run(ctx -> {
            HikariDataSource reads =
                    (HikariDataSource) ctx.getBean(IndexDatabase.class).reads();
            assertThat(reads.getMaximumPoolSize()).isEqualTo(IndexWiring.DEFAULT_READERS);
            assertThat(reads.getConnectionTimeout()).isEqualTo(IndexWiring.DEFAULT_READ_TIMEOUT.toMillis());
        });
    }

    /** {@code skeptic.index.*} is bound and checked: a mistyped value stops the start instead of turning the job off. */
    @Test
    void aMistypedIndexPropertyStopsTheStart() {
        context()
                .withPropertyValues("skeptic.index.enabled=ture")
                .run(ctx -> assertThat(ctx).hasFailed());
        context()
                .withPropertyValues("skeptic.index.readers=0")
                .run(ctx -> assertThat(ctx).hasFailed());
        context()
                .withPropertyValues("skeptic.index.nightly-at=3am")
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    /** The index job's indexer, writing through the database's write pool as {@code IndexWiring}'s job does. */
    private JavaIndexer indexer(IndexDatabase database) {
        return new JavaIndexer(
                database.dataSource(),
                new ScriptedProcessRunner(),
                new MutableClock(),
                IndexerConfig.jdkOnly(temp.resolve("work")));
    }
}
