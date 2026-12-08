package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Indexes netspring's {@code master} from Skeptic's main clone and checks S1's budget and resolution (IDX-1
 * acceptance). The clone is only read: {@code git rev-parse} and {@code git archive} of the Java files and
 * {@code maven_install.json} into the test's temporary directory, which is indexed and then deleted. Nothing is
 * fetched or checked out, and no config changes.
 *
 * <p>Override the locations with {@code SKEPTIC_NETSPRING_REPO}, {@code SKEPTIC_BAZEL_CACHE} and the commit with
 * {@code SKEPTIC_NETSPRING_COMMIT}.
 */
@Tag("netspring")
class NetspringSmokeTest {

    /** S1 measured 99.64% to 99.78% strict on three commits. */
    private static final double MIN_RESOLUTION = 0.995;

    /** DESIGN §9.2: a full commit in under 3 minutes. S1's generation and bind took about 20 s. */
    private static final Duration MAX_DURATION = Duration.ofMinutes(3);

    /**
     * S1's 2 GB budget. The sampled heap peak includes garbage and can never exceed {@code -Xmx}, so comparing it
     * with the budget proves nothing. The budget is enforced by running in a JVM capped at it: a bind that needs
     * more fails with {@code OutOfMemoryError} and the run is not {@code READY}. The test checks the cap holds.
     */
    private static final long MAX_HEAP = 2L * 1024 * 1024 * 1024;

    @TempDir
    Path temp;

    @Test
    void indexesNetspringMasterWithinS1Budget() {
        String home = System.getProperty("user.home");
        Path repo = Path.of(env("SKEPTIC_NETSPRING_REPO").orElse(home + "/.skeptic/repo"));
        Path cache = Path.of(env("SKEPTIC_BAZEL_CACHE")
                .orElse("/private/var/tmp/_bazel_" + System.getProperty("user.name")
                        + "/cache/repos/v1/content_addressable/sha256"));
        assumeTrue(Files.isDirectory(repo), "no netspring clone at " + repo);
        assumeTrue(Files.isDirectory(cache), "no Bazel cache at " + cache);

        ProcessRunner processes = ProcessRunners.jdk();
        CommitSha commit = CommitSha.of(git(
                        processes,
                        repo,
                        "rev-parse",
                        "--verify",
                        "--quiet",
                        env("SKEPTIC_NETSPRING_COMMIT").orElse("master") + "^{commit}")
                .strip());
        Path tree = temp.resolve("tree");
        Path tar = temp.resolve("src.tar");
        git(
                processes,
                repo,
                "archive",
                "--format=tar",
                "-o",
                tar.toString(),
                commit.hex(),
                "--",
                ":(glob)**/*.java",
                "maven_install.json");
        run(processes, temp, "mkdir", "-p", tree.toString());
        run(processes, temp, "tar", "-xf", tar.toString(), "-C", tree.toString());

        try (IndexFixture fixture = new IndexFixture(temp)) {
            JavaIndexer indexer = fixture.indexer(IndexerConfig.netspring(temp.resolve("work"), cache), processes);
            long started = System.nanoTime();
            IndexReport report = indexer.index(commit, tree);
            Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

            SqliteCodeFacts facts = fixture.facts();
            long streamStart = System.nanoTime();
            long symbols;
            long references;
            try (Stream<SymbolFact> s = facts.symbols(commit)) {
                symbols = s.count();
            }
            try (Stream<ReferenceFact> r = facts.references(commit)) {
                references = r.count();
            }
            System.out.printf("Bulk streams read in %d ms%n", (System.nanoTime() - streamStart) / 1_000_000);
            long dbBytes = fixture.database.file().toFile().length();
            System.out.printf(
                    "netspring %s: %s in %d s (recorded %s), heap peak %.2f GiB, strict resolution %.2f%%, %d files,"
                            + " %d generated, %d call sites, %d compile errors, %d missing jars %s, %d symbols,"
                            + " %d references, index.db %.0f MB, note: %s%n",
                    commit.shortHex(),
                    report.state(),
                    elapsed.toSeconds(),
                    report.duration().map(Duration::toString).orElse("-"),
                    report.heapPeakBytes().orElse(0) / 1073741824.0,
                    report.resolutionRate() * 100,
                    report.files(),
                    report.generatedFiles(),
                    report.callSites(),
                    report.compileErrors(),
                    report.missingArtifacts().size(),
                    report.missingArtifacts(),
                    symbols,
                    references,
                    dbBytes / 1e6,
                    report.error().orElse("-"));
            System.out.println("Top unresolved packages: "
                    + report.unresolvedTypes().entrySet().stream()
                            .sorted((a, b) -> b.getValue() - a.getValue())
                            .limit(10)
                            .toList());

            assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
            assertThat(report.generatedFiles())
                    .as("Immutables sources generated")
                    .isGreaterThan(100);
            assertThat(report.resolutionRate()).isGreaterThanOrEqualTo(MIN_RESOLUTION);
            assertThat(elapsed).isLessThan(MAX_DURATION);
            assertThat(Runtime.getRuntime().maxMemory())
                    .as("the netspring JVM must be capped at the 2 GB budget for READY to prove the bind fits it")
                    .isLessThanOrEqualTo(MAX_HEAP);
            assertThat(report.heapPeakBytes()).isPresent();
            assertThat(symbols).isPositive();
            assertThat(references).isGreaterThan(report.callSites());
        }
    }

    private static String git(ProcessRunner processes, Path repo, String... args) {
        String[] command = new String[args.length + 1];
        command[0] = "git";
        System.arraycopy(args, 0, command, 1, args.length);
        return run(processes, repo, command);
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
