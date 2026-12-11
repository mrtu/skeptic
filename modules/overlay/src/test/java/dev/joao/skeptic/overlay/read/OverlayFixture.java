package dev.joao.skeptic.overlay.read;

import static dev.joao.skeptic.core.testing.OverlayQueryContract.CALCULATOR_FILE;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.CONTROLLER_FILE;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.HANDLER_FILE;

import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * {@code fixtures/overlay} copied to a temporary directory, with a fake main clone and index for minispring.
 *
 * <p>Commits: {@code overlay} (what every module's {@code status.sourceHash} resolves to), {@code changed} (the
 * handler file edited), {@code gone} (the handler file deleted) and {@code other} (an unrelated commit). Only
 * {@code overlay} is indexed.
 */
final class OverlayFixture {
    /** {@code pr101.head} from {@code fixtures/git/expected-manifest.json}, as every fixture {@code meta.json} has it. */
    static final String SOURCE_HASH = "96c6d8484715281fdbe6dd51828350e4a113ae41";

    static final String GRAPHQL = "polymon/handlers/graphql";
    static final String COMMON_FETCHERS_FILE = "polymon/handlers/graphql/CommonFetchers.java";
    static final String SCHEMA_FILE = "polymon/handlers/graphql/schema/experiment.graphqls";
    static final String MIGRATION_FILE = "opal/migrations/V001__CreateExperimentsTable.java";
    static final String MODEL_FILE = "polymon/model/Experiment.java";

    static final String POLYMON_META = "polymon/.ai/meta.json";
    static final String POLYMON_INDEX = "polymon/.ai/index.json";
    static final String POLYMON_FINDINGS = "polymon/.ai/findings.json";
    static final String GRAPHQL_META = "polymon/handlers/graphql/.ai/meta.json";
    static final String GRAPHQL_INDEX = "polymon/handlers/graphql/.ai/index.json";
    static final String GRAPHQL_FINDINGS = "polymon/handlers/graphql/.ai/findings.json";
    static final String OPAL_META = "opal/.ai/meta.json";
    static final String OPAL_INDEX = "opal/.ai/index.json";

    static final SymbolId SYNC = SymbolId.of("io.example.polymon.handlers.graphql.CommonFetchers#sync("
            + "io.example.polymon.handlers.graphql.DataFetcherFunction)");
    static final SymbolId LIST = SymbolId.of("io.example.polymon.rest.ExperimentController#listExperiments()");
    static final SymbolId HANDLER_LIST = SymbolId.of("io.example.polymon.handlers.graphql.ExperimentHandler"
            + "#listExperiments(io.example.polymon.handlers.graphql.DataFetcherContext)");
    static final SymbolId MIGRATE =
            SymbolId.of("io.example.opal.migrations.V001__CreateExperimentsTable#migrate(io.example.Context)");

    final Path checkout;
    final InMemoryGit git;

    /** {@link #git} as the reader sees it. It resolves {@code <hash>^{commit}} as git's {@code rev-parse} does. */
    final GitObjects objects;

    final InMemoryCodeFacts facts = new InMemoryCodeFacts();
    final MutableClock clock = new MutableClock();

    OverlayFixture(Path tempDir) {
        this.checkout = tempDir.resolve("checkout");
        copy(repoRoot().resolve("fixtures/overlay"), checkout);
        Map<String, String> tree = new LinkedHashMap<>();
        tree.put(HANDLER_FILE, "package io.example.polymon.handlers.graphql;\nclass ExperimentHandler {}\n");
        tree.put(COMMON_FETCHERS_FILE, "class CommonFetchers {}\n");
        tree.put(CALCULATOR_FILE, "class Calculator {}\n");
        tree.put(CONTROLLER_FILE, "class ExperimentController {}\n");
        tree.put(SCHEMA_FILE, "type Query { experiment: Experiment }\n");
        tree.put(MIGRATION_FILE, "class V001__CreateExperimentsTable {}\n");
        tree.put(MODEL_FILE, "class Experiment {}\n");
        this.git = InMemoryGit.of(RepoSpec.builder()
                .commit("overlay", List.of(), tree)
                .change("changed", "overlay", Map.of(HANDLER_FILE, "class ExperimentHandler { int edited; }\n"))
                .without("gone", "overlay", HANDLER_FILE)
                .change("other", "overlay", Map.of("README.md", "unrelated\n"))
                .ref(SOURCE_HASH, "overlay")
                .build());
        this.objects = git;
        facts.at(overlay())
                .type("io.example.polymon.handlers.graphql.ExperimentHandler", HANDLER_FILE, 10, 50)
                .method(
                        "io.example.polymon.handlers.graphql.ExperimentHandler#getExperiment("
                                + "io.example.polymon.handlers.graphql.DataFetcherContext)",
                        HANDLER_FILE,
                        24,
                        27)
                .method(HANDLER_LIST.value(), HANDLER_FILE, 29, 32)
                .type("io.example.polymon.handlers.graphql.CommonFetchers", COMMON_FETCHERS_FILE, 6, 30)
                .method(SYNC.value(), COMMON_FETCHERS_FILE, 8, 10)
                .type("io.example.polymon.overloads.Calculator", CALCULATOR_FILE, 3, 16)
                .method("io.example.polymon.overloads.Calculator#add(int,int)", CALCULATOR_FILE, 5, 7)
                .method("io.example.polymon.overloads.Calculator#add(double,double)", CALCULATOR_FILE, 9, 11)
                .method("io.example.polymon.overloads.Calculator#add(int,int,int)", CALCULATOR_FILE, 13, 15)
                .type("io.example.polymon.rest.ExperimentController", CONTROLLER_FILE, 15, 49)
                .method("io.example.polymon.rest.ExperimentController#getExperiment(long)", CONTROLLER_FILE, 17, 21)
                .method(
                        "io.example.polymon.rest.ExperimentController#getExperiment(java.lang.String)",
                        CONTROLLER_FILE,
                        42,
                        44)
                .method(
                        "io.example.polymon.rest.ExperimentController#getExperiment(long,boolean)",
                        CONTROLLER_FILE,
                        46,
                        48)
                .method(LIST.value(), CONTROLLER_FILE, 23, 27)
                .symbol(
                        SymbolKind.FIELD,
                        "io.example.polymon.rest.ExperimentController#service",
                        CONTROLLER_FILE,
                        16,
                        16)
                .type("io.example.opal.migrations.V001__CreateExperimentsTable", MIGRATION_FILE, 6, 14)
                .method(MIGRATE.value(), MIGRATION_FILE, 9, 12);
    }

    CommitSha overlay() {
        return git.sha("overlay");
    }

    CommitSha changed() {
        return git.sha("changed");
    }

    CommitSha gone() {
        return git.sha("gone");
    }

    CommitSha other() {
        return git.sha("other");
    }

    OverlayReader reader() {
        return new OverlayReader(checkout, objects, facts, clock);
    }

    OverlayReader reader(OverlayLimits limits) {
        return new OverlayReader(checkout, objects, facts, clock, limits);
    }

    Path file(String relative) {
        return checkout.resolve(relative);
    }

    void write(String relative, String content) {
        try {
            Path path = file(relative);
            Files.createDirectories(path.getParent());
            Files.writeString(path, content);
            // A later modification time even on file systems with coarse timestamps
            Files.setLastModifiedTime(
                    path, FileTime.fromMillis(Files.getLastModifiedTime(path).toMillis() + 10_000));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Replaces text in a checkout file, failing when it is not there. */
    void replace(String relative, String from, String to) {
        String content = read(relative);
        if (!content.contains(from)) {
            throw new IllegalArgumentException(relative + " does not hold " + from);
        }
        write(relative, content.replace(from, to));
    }

    String read(String relative) {
        try {
            return Files.readString(file(relative));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Path repoRoot() {
        Path dir = Paths.get(System.getProperty("user.dir")).toAbsolutePath();
        while (dir != null && !Files.exists(dir.resolve("settings.gradle.kts"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("no repository root above " + System.getProperty("user.dir"));
        }
        return dir;
    }

    private static void copy(Path from, Path to) {
        try (Stream<Path> paths = Files.walk(from)) {
            for (Path p : paths.toList()) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(p, target);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
