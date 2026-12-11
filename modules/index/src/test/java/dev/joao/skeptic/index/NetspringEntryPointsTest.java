package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.index.entry.EntryDetail;
import dev.joao.skeptic.index.entry.EntryPointCheck;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Indexes netspring's {@code master} with its schema files and checks the entry points (IDX-2 acceptance): at least
 * 95% of the root schema fields matched to a resolver, the counts per kind in DESIGN §1.4's ranges, and the run still
 * within S1's time and heap budget. The clone is only read, as in {@link NetspringSmokeTest}: {@code git archive} of
 * the Java files, the {@code .graphqls} and {@code .graphql} files and {@code maven_install.json} into the test's temporary directory.
 *
 * <p>Override the locations with {@code SKEPTIC_NETSPRING_REPO}, {@code SKEPTIC_BAZEL_CACHE} and the commit with
 * {@code SKEPTIC_NETSPRING_COMMIT}.
 */
@Tag("netspring")
class NetspringEntryPointsTest {

    private static final double MIN_SCHEMA_MATCH = 0.95;
    private static final Duration MAX_DURATION = Duration.ofMinutes(3);
    private static final long MAX_HEAP = 2L * 1024 * 1024 * 1024;

    @TempDir
    Path temp;

    @Test
    void matchesTheRootSchemaFieldsAndFindsEveryKind() {
        String home = System.getProperty("user.home");
        Path repo = Path.of(env("SKEPTIC_NETSPRING_REPO").orElse(home + "/.skeptic/repo"));
        Path cache = Path.of(env("SKEPTIC_BAZEL_CACHE")
                .orElse("/private/var/tmp/_bazel_" + System.getProperty("user.name")
                        + "/cache/repos/v1/content_addressable/sha256"));
        assumeTrue(Files.isDirectory(repo), "no netspring clone at " + repo);
        assumeTrue(Files.isDirectory(cache), "no Bazel cache at " + cache);

        ProcessRunner processes = ProcessRunners.jdk();
        CommitSha commit = CommitSha.of(run(
                        processes,
                        repo,
                        "git",
                        "rev-parse",
                        "--verify",
                        "--quiet",
                        env("SKEPTIC_NETSPRING_COMMIT").orElse("master") + "^{commit}")
                .strip());
        Path tree = temp.resolve("tree");
        Path tar = temp.resolve("src.tar");
        run(
                processes,
                repo,
                "git",
                "archive",
                "--format=tar",
                "-o",
                tar.toString(),
                commit.hex(),
                "--",
                ":(glob)**/*.java",
                ":(glob)**/*.graphqls",
                ":(glob)**/*.graphql",
                "maven_install.json");
        run(processes, temp, "mkdir", "-p", tree.toString());
        run(processes, temp, "tar", "-xf", tar.toString(), "-C", tree.toString());

        try (IndexFixture fixture = new IndexFixture(temp)) {
            JavaIndexer indexer = fixture.indexer(IndexerConfig.netspring(temp.resolve("work"), cache), processes);
            long started = System.nanoTime();
            IndexReport report = indexer.index(commit, tree);
            Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
            assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);

            List<EntryPointFact> entryPoints = fixture.facts().entryPoints(commit);
            Map<EntryPointKind, Long> perKind = new EnumMap<>(EntryPointKind.class);
            entryPoints.forEach(e -> perKind.merge(e.kind(), 1L, Long::sum));
            long errorHandlerFiles = distinct(entryPoints, EntryPointKind.ERROR_HANDLER, EntryDetail.CLASS);
            long restClasses = distinct(entryPoints, EntryPointKind.REST, EntryDetail.CLASS);
            long wrapped = entryPoints.stream()
                    .filter(e -> e.detail().containsKey(EntryDetail.WRAPPER))
                    .count();
            long viaFactory = entryPoints.stream()
                    .filter(e -> e.detail().containsKey(EntryDetail.VIA))
                    .count();
            EntryPointCheck check = fixture.store().entryPointCheck(commit).orElseThrow();
            EntryPointCheck.Summary summary = check.summary();

            System.out.printf(
                    "netspring %s: %d s, heap peak %.2f GiB, %d entry points %s, REST classes %d, error handler"
                            + " classes %d, %d wrapped fetchers, %d via a factory%n",
                    commit.shortHex(),
                    elapsed.toSeconds(),
                    report.heapPeakBytes().orElse(0) / 1073741824.0,
                    entryPoints.size(),
                    perKind,
                    restClasses,
                    errorHandlerFiles,
                    wrapped,
                    viaFactory);
            System.out.printf(
                    "Schema check: %d files, %d of %d root fields matched (%.2f%%), %d fetchers without a schema"
                            + " field%n",
                    summary.schemaFiles(),
                    summary.matched(),
                    summary.matched() + summary.withoutResolver(),
                    summary.matchRate() * 100,
                    summary.withoutSchemaField());
            check.withoutResolver()
                    .forEach(f -> System.out.println("  no resolver: " + f.type() + "." + f.field() + " at " + f.at()));
            check.withoutSchemaField()
                    .forEach(f ->
                            System.out.println("  no schema field: " + f.type() + "." + f.field() + " at " + f.at()));
            System.out.println("Note: " + report.error().orElse("-"));

            assertThat(summary.matched() + summary.withoutResolver())
                    .as("root fields: S6b counted 306 with graphql-java")
                    .isGreaterThan(250);
            assertThat(summary.matchRate()).isGreaterThanOrEqualTo(MIN_SCHEMA_MATCH);
            // DESIGN §1.4 at 6e42f46d14, with room for master having moved on
            assertThat(perKind.getOrDefault(EntryPointKind.SERVLET_FILTER, 0L)).isBetween(5L, 10L);
            assertThat(errorHandlerFiles).isBetween(4L, 9L);
            assertThat(perKind.getOrDefault(EntryPointKind.MIGRATION, 0L)).isBetween(9L, 15L);
            assertThat(perKind.getOrDefault(EntryPointKind.MAIN, 0L)).isBetween(15L, 22L);
            assertThat(perKind.getOrDefault(EntryPointKind.GRAPHQL_FIELD, 0L)).isGreaterThan(200L);
            assertThat(perKind.getOrDefault(EntryPointKind.REST, 0L)).isGreaterThan(37L);
            assertThat(perKind.getOrDefault(EntryPointKind.BACKGROUND, 0L)).isPositive();
            assertThat(perKind.getOrDefault(EntryPointKind.LIFECYCLE, 0L)).isPositive();
            assertThat(perKind.getOrDefault(EntryPointKind.TEST, 0L)).isPositive();
            System.out.println("Wrappers: " + countBy(entryPoints, EntryDetail.WRAPPER));
            System.out.println("Factories: " + countBy(entryPoints, EntryDetail.VIA));
            // DESIGN §1.4 counts 191 factory calls such as sync(commonFetchers_.org(Experiment.class)). A factory
            // taking a resolver (a method reference) is a wrapper of it here, so fewer name a factory
            assertThat(viaFactory).as("fetchers made by a factory").isGreaterThan(50L);
            assertThat(elapsed).isLessThan(MAX_DURATION);
            assertThat(Runtime.getRuntime().maxMemory()).isLessThanOrEqualTo(MAX_HEAP);
        }
    }

    /** Count per value of a detail key, most first, the top 15. */
    private static List<Map.Entry<String, Long>> countBy(List<EntryPointFact> entryPoints, String key) {
        return entryPoints.stream()
                .filter(e -> e.detail().containsKey(key))
                .collect(Collectors.groupingBy(e -> e.detail().get(key), Collectors.counting()))
                .entrySet()
                .stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(15)
                .toList();
    }

    private static long distinct(List<EntryPointFact> entryPoints, EntryPointKind kind, String key) {
        return entryPoints.stream()
                .filter(e -> e.kind() == kind)
                .map(e -> e.detail().getOrDefault(key, ""))
                .collect(Collectors.toCollection(java.util.TreeSet::new))
                .size();
    }

    private static String run(ProcessRunner processes, Path dir, String... command) {
        ProcessResult result = processes.run(
                ProcessSpec.of(command).in(dir).timeout(Duration.ofMinutes(5)).build());
        assertThat(result.succeeded())
                .as(String.join(" ", command) + ": " + result.stderrText())
                .isTrue();
        return result.stdoutText();
    }

    private static Optional<String> env(String name) {
        return Optional.ofNullable(System.getenv(name)).filter(v -> !v.isBlank());
    }
}
