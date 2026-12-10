package dev.joao.skeptic.workflows.sync;

import static dev.joao.skeptic.workflows.sync.SyncFixture.await;
import static dev.joao.skeptic.workflows.sync.SyncFixture.pids;
import static dev.joao.skeptic.workflows.sync.SyncFixture.shellQuote;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Cancelling a sync, or a runaway skill script, stops the script and everything it started, and saves nothing. */
final class SyncCancellationTest {

    @TempDir
    Path tempDir;

    private final List<Long> leftovers = new ArrayList<>();

    @AfterEach
    void killLeftovers() {
        leftovers.forEach(pid -> ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly));
    }

    @Test
    void cancelDuringRecordingStopsTheScriptItsChildrenAndTheRecorderAndLeavesNoSnapshot() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        Path scriptPids = tempDir.resolve("script.pids");
        Path realGhPids = tempDir.resolve("real-gh.pids");
        Path finished = tempDir.resolve("finished");
        // The script, a sleep child, and the gh recorder JVM (the wrapper execs java), which runs a real gh that hangs
        fixture.script(
                "pr_context.sh", """
                #!/bin/sh
                echo $$ >> %1$s
                sleep 600 &
                echo $! >> %1$s
                gh pr view 101 --json title &
                echo $! >> %1$s
                wait
                touch %2$s
                """.formatted(shellQuote(scriptPids.toString()), shellQuote(finished.toString())));
        Path hangingGh = tempDir.resolve("real-bin/hanging-gh");
        SyncFixture.write(
                hangingGh, "#!/bin/sh\necho $$ >> " + shellQuote(realGhPids.toString()) + "\nexec sleep 600\n");
        SyncFixture.executable(hangingGh);
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        SyncHandler handler = fixture.handler(
                fixture.settings(hangingGh, Optional.empty(), Optional.empty()),
                snapshots,
                new FactsBuilder(List.of(), new MutableClock()),
                new InMemoryFactsStore());
        TestJobContext context = new TestJobContext();
        JobId job = JobId.of("01JDSYNC0000000000000000AA");

        CompletableFuture<Void> run = runAsync(handler, job, context);
        await("the recorder to start the real gh", () -> lines(realGhPids) == 1 && lines(scriptPids) == 3);
        List<Long> pids = new ArrayList<>(pids(scriptPids));
        pids.addAll(pids(realGhPids));
        leftovers.addAll(pids);
        assertThat(ProcessHandle.of(pids.get(2)).flatMap(h -> h.info().command()))
                .as("the third pid is the recorder JVM")
                .hasValueSatisfying(command -> assertThat(command).endsWith("java"));

        context.cancel();

        assertThatThrownBy(() -> run.get(2, TimeUnit.MINUTES)).hasRootCauseInstanceOf(CancellationException.class);
        // script, sleep child, recorder JVM, and the real gh behind it
        for (long pid : pids) {
            await(
                    "process " + pid + " to be gone",
                    () -> ProcessHandle.of(pid)
                            .map(ProcessHandle::isAlive)
                            .orElse(false)
                            .equals(false));
        }
        assertThat(finished).doesNotExist();
        assertThat(context.stages()).doesNotContainKey("recording");
        assertThat(snapshots.latest(PrNumber.of(101))).isEmpty();
        assertThat(fixture.runDir(job).resolve("sync"))
                .as("the recorders are removed")
                .doesNotExist();
    }

    @Test
    void cancelAfterTheScriptExitedWhileAnOrphanHoldsItsOutputStopsWaiting() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        Path pidFile = tempDir.resolve("pids");
        // The script exits at once, but a background child keeps its stdout open
        fixture.script("pr_context.sh", """
                #!/bin/sh
                echo $$ >> %1$s
                sleep 600 &
                echo $! >> %1$s
                exit 0
                """.formatted(shellQuote(pidFile.toString())));
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        SyncHandler handler = handler(fixture, snapshots);
        TestJobContext context = new TestJobContext();

        CompletableFuture<Void> run = runAsync(handler, JobId.of("01JDSYNC0000000000000000AD"), context);
        await("the script to write both pids", () -> lines(pidFile) == 2);
        long script = pids(pidFile).get(0);
        leftovers.addAll(pids(pidFile));
        await(
                "the script to exit",
                // One lookup: the script may exit between two, which made orElseThrow fail under load
                () -> ProcessHandle.of(script).map(h -> !h.isAlive()).orElse(true));

        context.cancel();

        assertThatThrownBy(() -> run.get(2, TimeUnit.MINUTES)).hasRootCauseInstanceOf(CancellationException.class);
        assertThat(context.stages()).doesNotContainKey("recording");
        assertThat(snapshots.latest(PrNumber.of(101))).isEmpty();
    }

    @Test
    void cancelBeforeAStageRunsNothing() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        Path ran = tempDir.resolve("ran");
        fixture.script("pr_context.sh", "#!/bin/sh\ntouch '" + ran + "'\n");
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        TestJobContext context = new TestJobContext();
        context.cancel();

        handler(fixture, snapshots).handle(JobId.of("01JDSYNC0000000000000000AB"), params(), context);

        assertThat(context.stages()).isEmpty();
        assertThat(ran).doesNotExist();
        assertThat(snapshots.latest(PrNumber.of(101))).isEmpty();
    }

    @Test
    void oversizedScriptOutputFailsTheStage() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        fixture.script("pr_context.sh", "#!/bin/sh\nhead -c 17000000 /dev/zero\n");
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        TestJobContext context = new TestJobContext();

        assertThatThrownBy(() ->
                        handler(fixture, snapshots).handle(JobId.of("01JDSYNC0000000000000000AC"), params(), context))
                .hasMessageContaining("byte limit");
        assertThat(context.stages()).doesNotContainKey("recording");
        assertThat(snapshots.latest(PrNumber.of(101))).isEmpty();
    }

    private static SyncHandler handler(SyncFixture fixture, InMemoryPrSnapshots snapshots) {
        return fixture.handler(
                fixture.settings(fixture.fakeGh(), Optional.empty(), Optional.empty()),
                snapshots,
                new FactsBuilder(List.of(), new MutableClock()),
                new InMemoryFactsStore());
    }

    private static CompletableFuture<Void> runAsync(SyncHandler handler, JobId job, TestJobContext context) {
        return CompletableFuture.runAsync(() -> {
            try {
                handler.handle(job, params(), context);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static int lines(Path file) {
        return Files.exists(file) ? pids(file).size() : 0;
    }

    private static String params() {
        return SyncParams.serialise(new SyncParams(PrNumber.of(101), null, null, "master", List.of()));
    }
}
