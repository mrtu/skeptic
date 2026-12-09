package dev.joao.skeptic.workflows.index;

import static dev.joao.skeptic.workflows.index.IndexHarness.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.index.ImmutablesProcessor;
import dev.joao.skeptic.index.IndexReport;
import dev.joao.skeptic.index.IndexerConfig;
import dev.joao.skeptic.workflows.internal.index.ReportJson;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The child's side: arguments, the report it writes, and stopping when the parent goes. */
class IndexLauncherTest {
    private static final CommitSha COMMIT = CommitSha.of("a".repeat(40));

    @TempDir
    Path temp;

    @Test
    void argumentsRoundTripWithEveryOption() {
        IndexerConfig config = new IndexerConfig(
                temp.resolve("work"),
                Optional.of(temp.resolve("cache")),
                Optional.of(ImmutablesProcessor.NETSPRING),
                Path.of("/usr/bin/javac"),
                "21",
                Duration.ofSeconds(90));
        List<String> args = IndexLauncher.arguments(
                COMMIT, temp.resolve("src"), temp.resolve("index.db"), temp.resolve("r"), config);

        IndexLauncher.Request request = IndexLauncher.parse(args);

        assertThat(request)
                .isEqualTo(new IndexLauncher.Request(
                        COMMIT, temp.resolve("src"), temp.resolve("index.db"), temp.resolve("r"), config));
    }

    @Test
    void argumentsRoundTripWithoutTheOptionalOnes() {
        IndexerConfig config = IndexerConfig.jdkOnly(temp.resolve("work"));
        List<String> args = IndexLauncher.arguments(
                COMMIT, temp.resolve("src"), temp.resolve("index.db"), temp.resolve("r"), config);

        assertThat(args).doesNotContain("--bazel-cache", "--immutables");
        assertThat(IndexLauncher.parse(args).config()).isEqualTo(config);
    }

    @Test
    void wrongArgumentsAreAUsageErrorAndRunNothing() {
        List<String> good = IndexLauncher.arguments(
                COMMIT, temp, temp.resolve("index.db"), temp.resolve("r"), IndexerConfig.jdkOnly(temp));
        List<List<String>> bad = new ArrayList<>();
        bad.add(good.subList(0, good.size() - 2));
        bad.add(with(good, "--unknown", "x"));
        bad.add(with(good, "--commit", COMMIT.hex()));
        bad.add(with(good, "--immutables", "no-colons"));
        bad.add(with(good.subList(0, good.size() - 1), "--bazel-cache"));
        bad.add(replace(good, "--commit", "abc"));
        bad.add(replace(good, "--generation-timeout-ms", "0"));
        bad.add(replace(good, "--generation-timeout-ms", "soon"));
        bad.add(List.of("positional"));

        for (List<String> args : bad) {
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            int status = IndexLauncher.run(
                    args.toArray(String[]::new),
                    new MutableClock(),
                    ProcessRunners.jdk(),
                    InputStream.nullInputStream(),
                    () -> {},
                    new PrintStream(err, true, StandardCharsets.UTF_8));
            assertThat(status).as("%s", args).isEqualTo(IndexLauncher.USAGE);
            assertThat(err.toString(StandardCharsets.UTF_8)).as("%s", args).startsWith("index: ");
        }
        assertThat(temp.resolve("index.db")).doesNotExist();
    }

    @Test
    void aRunWritesItsReportForTheParent() throws Exception {
        Path source = temp.resolve("src");
        Files.createDirectories(source.resolve("io/x"));
        Files.writeString(source.resolve("io/x/Hello.java"), IndexHarness.HELLO);
        Path report = temp.resolve("report.json");
        AtomicBoolean gone = new AtomicBoolean();
        try (PipedOutputStream parent = new PipedOutputStream();
                PipedInputStream link = new PipedInputStream(parent)) {
            int status = IndexLauncher.run(
                    args(source, report),
                    Clock.fixed(TestIndexMains.NOW, ZoneOffset.UTC),
                    ProcessRunners.jdk(),
                    link,
                    () -> gone.set(true),
                    System.err);

            assertThat(status).isEqualTo(IndexLauncher.OK);
            assertThat(gone).isFalse();
        }
        IndexReport written = ReportJson.read(Files.readString(report));
        assertThat(written.commit()).isEqualTo(COMMIT);
        assertThat(written.state()).isEqualTo(IndexStatus.State.READY);
        assertThat(written.files()).isEqualTo(1);
        assertThat(written.startedAt()).isEqualTo(TestIndexMains.NOW);
        assertThat(temp.resolve("report.json.partial")).doesNotExist();
    }

    @Test
    void aDatabaseThatCannotBeOpenedIsAnError() throws Exception {
        Path source = temp.resolve("src");
        Files.createDirectories(source);
        Files.createDirectories(temp.resolve("index.db"));
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        int status = IndexLauncher.run(
                args(source, temp.resolve("report.json")),
                new MutableClock(),
                ProcessRunners.jdk(),
                InputStream.nullInputStream(),
                () -> {},
                new PrintStream(err, true, StandardCharsets.UTF_8));

        assertThat(status).isEqualTo(IndexLauncher.ERROR);
        assertThat(err.toString(StandardCharsets.UTF_8)).startsWith("index: ");
        assertThat(temp.resolve("report.json")).doesNotExist();
    }

    @Test
    void theEndOfTheParentsStreamStopsTheChild() throws Exception {
        AtomicBoolean gone = new AtomicBoolean();
        PipedOutputStream parent = new PipedOutputStream();
        PipedInputStream link = new PipedInputStream(parent);
        // A source tree that is not a directory: the run fails at once, the watch outlives it
        Path source = Files.writeString(temp.resolve("not-a-dir"), "");
        IndexLauncher.run(
                args(source, temp.resolve("report.json")),
                new MutableClock(),
                ProcessRunners.jdk(),
                link,
                () -> gone.set(true),
                new PrintStream(java.io.OutputStream.nullOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(gone).isFalse();

        parent.close();

        await("the watch to see the parent go", gone::get);
    }

    @Test
    void theReportJsonRoundTrips() throws IOException {
        IndexReport report = new IndexReport(
                COMMIT,
                IndexStatus.State.READY,
                3,
                2,
                0.75,
                12,
                java.util.Map.of("org.lib", 2),
                List.of("g:a:1"),
                4,
                Optional.of("a note"),
                TestIndexMains.NOW,
                Optional.of(TestIndexMains.NOW.plusSeconds(5)),
                Optional.of(Duration.ofSeconds(5)),
                java.util.OptionalLong.of(1L << 30));

        assertThat(ReportJson.read(ReportJson.write(report))).isEqualTo(report);
        assertThat(ReportJson.summary(report))
                .isEqualTo("READY: 3 files, 2 generated, 75.00% strict resolution, 12 call sites, 1 missing jars,"
                        + " 4 compile errors, 5000 ms, heap peak 1024 MiB. a note");
        assertThatThrownBy(() -> ReportJson.read("{}")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theReportJsonCarriesTheSkippedUnitsAndTheRun() {
        // Wave M3 review: the index-report event and the stage payload said 0 skipped whatever the run skipped
        IndexReport report = new IndexReport(
                COMMIT,
                IndexStatus.State.READY,
                3,
                2,
                0.75,
                12,
                java.util.Map.of(),
                List.of(),
                0,
                Optional.empty(),
                TestIndexMains.NOW,
                Optional.of(TestIndexMains.NOW.plusSeconds(5)),
                Optional.of(Duration.ofSeconds(5)),
                java.util.OptionalLong.empty(),
                7,
                42);

        IndexReport read = ReportJson.read(ReportJson.write(report));

        assertThat(read).isEqualTo(report);
        assertThat(read.skippedUnits()).isEqualTo(7);
        assertThat(read.run()).isEqualTo(42);
        assertThat(ReportJson.summary(report)).contains("7 files skipped");
    }

    private String[] args(Path source, Path report) {
        return IndexLauncher.arguments(
                        COMMIT, source, temp.resolve("index.db"), report, IndexerConfig.jdkOnly(temp.resolve("work")))
                .toArray(String[]::new);
    }

    private static List<String> with(List<String> args, String... more) {
        List<String> all = new ArrayList<>(args);
        all.addAll(List.of(more));
        return all;
    }

    private static List<String> replace(List<String> args, String flag, String value) {
        List<String> all = new ArrayList<>(args);
        all.set(all.indexOf(flag) + 1, value);
        return all;
    }
}
