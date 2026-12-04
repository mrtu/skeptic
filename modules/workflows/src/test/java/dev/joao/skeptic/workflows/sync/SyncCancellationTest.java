package dev.joao.skeptic.workflows.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Cancelling a sync, or a runaway skill script, stops the script and saves nothing. */
final class SyncCancellationTest {
    private static final String GITHUB_URL = "https://github.com/netspringio/netspring";

    @TempDir
    Path tempDir;

    private final ProcessRunner runner = ProcessRunners.jdk();

    @Test
    void cancelDuringRecordingStopsTheScriptAndLeavesNoSnapshot() throws Exception {
        Path pidFile = tempDir.resolve("script.pid");
        Path finished = tempDir.resolve("finished");
        Path skill = fakeSkill("#!/bin/sh\necho $$ > '" + pidFile + "'\nsleep 60\ntouch '" + finished + "'\n");
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        InMemoryFactsStore facts = new InMemoryFactsStore();
        SyncHandler handler = handler(skill, snapshots, facts);
        TestJobContext context = new TestJobContext();
        JobId job = JobId.of("01JDSYNC0000000000000000AA");

        CompletableFuture<Void> run = CompletableFuture.runAsync(() -> {
            try {
                handler.handle(job, params(), context);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        for (int i = 0; i < 200 && !Files.exists(pidFile); i++) {
            Thread.sleep(50);
        }
        assertThat(pidFile).exists();
        long pid = Long.parseLong(Files.readString(pidFile).trim());

        long cancelledAt = System.nanoTime();
        context.cancel();
        assertThatThrownBy(() -> run.get(10, TimeUnit.SECONDS)).hasRootCauseInstanceOf(CancellationException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - cancelledAt)).isLessThan(Duration.ofSeconds(5));
        assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive)).isNotEqualTo(Optional.of(true));
        assertThat(finished).doesNotExist();
        assertThat(context.stages()).doesNotContainKey("recording");
        assertThat(snapshots.latest(PrNumber.of(101))).isEmpty();
        assertThat(tempDir.resolve("runs").resolve(job.value()).resolve("sync"))
                .as("the recorders are removed")
                .doesNotExist();
    }

    @Test
    void cancelBeforeAStageRunsNothing() throws Exception {
        Path ran = tempDir.resolve("ran");
        Path skill = fakeSkill("#!/bin/sh\ntouch '" + ran + "'\n");
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        SyncHandler handler = handler(skill, snapshots, new InMemoryFactsStore());
        TestJobContext context = new TestJobContext();
        context.cancel();

        handler.handle(JobId.of("01JDSYNC0000000000000000AB"), params(), context);

        assertThat(context.stages()).isEmpty();
        assertThat(ran).doesNotExist();
        assertThat(snapshots.latest(PrNumber.of(101))).isEmpty();
    }

    @Test
    void oversizedScriptOutputFailsTheStage() throws Exception {
        Path skill = fakeSkill("#!/bin/sh\nhead -c 17000000 /dev/zero\n");
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        SyncHandler handler = handler(skill, snapshots, new InMemoryFactsStore());
        TestJobContext context = new TestJobContext();

        assertThatThrownBy(() -> handler.handle(JobId.of("01JDSYNC0000000000000000AC"), params(), context))
                .hasMessageContaining("byte limit");
        assertThat(context.stages()).doesNotContainKey("recording");
        assertThat(snapshots.latest(PrNumber.of(101))).isEmpty();
    }

    private SyncHandler handler(Path skillDir, InMemoryPrSnapshots snapshots, InMemoryFactsStore facts)
            throws Exception {
        Path origin = tempDir.resolve("origin.git");
        Path main = tempDir.resolve("main");
        exec(List.of("bash", findFixtures().resolve("git/make-repo.sh").toString(), origin.toString()));
        exec(List.of("git", "clone", "-q", origin.toString(), main.toString()));

        Path fakeGh = tempDir.resolve("real/gh");
        Files.createDirectories(fakeGh.getParent());
        Files.writeString(fakeGh, "#!/bin/sh\necho '{}'\n");
        Files.setPosixFilePermissions(fakeGh, PosixFilePermissions.fromString("rwxr-xr-x"));

        GitModule git = new GitModule(runner);
        MutableClock clock = new MutableClock();
        SyncSettings settings = new SyncSettings(
                fakeGh,
                Optional.empty(),
                skillDir,
                GITHUB_URL,
                main,
                tempDir.resolve("runs"),
                Path.of(System.getProperty("java.home"), "bin/java"),
                System.getProperty("java.class.path"),
                TestRecorderMain.class.getName());
        return new SyncHandler(
                git.mainClone(main, GITHUB_URL),
                git.objects(main),
                git.diffs(main),
                snapshots,
                new FactsBuilder(List.of(), clock),
                facts,
                runner,
                settings,
                clock);
    }

    private Path fakeSkill(String prContext) throws Exception {
        Path dir = tempDir.resolve("skill/scripts");
        Files.createDirectories(dir);
        Path script = dir.resolve("pr_context.sh");
        Files.writeString(script, prContext);
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        return dir;
    }

    private static String params() {
        return SyncParams.serialise(new SyncParams(PrNumber.of(101), null, null, "master", List.of()));
    }

    private void exec(List<String> command) {
        ProcessResult result = runner.run(
                ProcessSpec.of(command).timeout(Duration.ofSeconds(30)).build());
        assertThat(result.exitCode()).as(result.stderrText()).isZero();
    }

    private static Path findFixtures() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("fixtures/git/make-repo.sh");
            if (Files.exists(candidate)) {
                return current.resolve("fixtures");
            }
            current = current.getParent();
        }
        throw new AssertionError("fixtures not found");
    }
}
