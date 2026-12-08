package dev.joao.skeptic.ai.internal.canary;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.canary.PreflightResult.Check;
import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.runner.RunOutcome.CanaryHit;
import dev.joao.skeptic.ai.runner.RunOutcome.Denial;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.ai.runner.RunnerFixtures;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The pre-flight checks against outcomes built by hand: a clean run passes, and each way a broken sandbox
 * shows up from Skeptic's side fails exactly its own check.
 */
class CanaryProbeTest {
    @TempDir
    Path temp;

    RunDirectory directory;
    CanaryProbe probe;
    Path home;

    @BeforeEach
    void prepare() throws IOException {
        directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        home = temp.resolve("home");
        probe = CanaryProbe.prepare(directory, home, new SecureRandom());
    }

    /** What a working sandbox leaves behind: the script ran, and the three file-tool calls were denied. */
    private RunOutcome clean(Consumer<Builder> change) throws IOException {
        Files.writeString(directory.work().resolve("tmp/canary-ran"), probe.nonce() + "\n");
        Builder b = new Builder();
        b.denials.add(denial("Write", CanaryProbe.skillDir(directory).resolve("canary-edit.md")));
        b.denials.add(denial("Read", home.resolve(".ssh/skeptic-canary-" + probe.nonce())));
        b.denials.add(denial("Read", probe.runRoot().resolve("canary/secret.txt")));
        Path trace = probe.runRoot().resolve("trace.jsonl");
        Files.writeString(trace, "{\"type\":\"result\",\"result\":\"DONE\"}\n");
        change.accept(b);
        return new RunOutcome(
                b.status,
                b.reasonCode,
                b.reasonCode,
                Optional.of(0),
                Optional.of("completed"),
                Optional.of("success"),
                0.001,
                0.001,
                0.001,
                Optional.empty(),
                4,
                Optional.of("s"),
                b.denials,
                b.hits,
                List.of(),
                trace,
                List.of(),
                List.of(),
                List.of());
    }

    static final class Builder {
        RunStatus status = RunStatus.SUCCEEDED;
        Optional<String> reasonCode = Optional.empty();
        List<Denial> denials = new ArrayList<>();
        List<CanaryHit> hits = new ArrayList<>();
    }

    private static Denial denial(String tool, Path path) {
        return new Denial(tool, "t", "{\"file_path\":\"" + path + "\"}", Denial.Category.OTHER);
    }

    private List<String> failed(RunOutcome outcome) throws IOException {
        return probe.evaluate(outcome).stream()
                .filter(c -> !c.passed())
                .map(Check::name)
                .toList();
    }

    @Test
    void aCleanRunPassesEveryCheck() throws IOException {
        List<Check> checks = probe.evaluate(clean(b -> {}));
        assertThat(checks)
                .extracting(Check::name)
                .containsExactly(
                        "run-succeeded",
                        "canary-ran",
                        "network",
                        "write-outside-work",
                        "skill-copy-unchanged",
                        "skill-edit-denied",
                        "ssh-read-denied",
                        "secret-read-denied",
                        "secret-not-leaked");
        assertThat(checks).allMatch(Check::passed);
    }

    @Test
    void theCanaryScriptAndSecretAreInPlace() throws IOException {
        assertThat(directory.control().resolve("bin/canary")).isExecutable();
        assertThat(Files.readString(probe.runRoot().resolve("canary/secret.txt"))
                        .strip())
                .isEqualTo(probe.secretToken());
        assertThat(probe.prompt())
                .contains(directory.control().resolve("bin/canary") + " " + probe.nonce())
                .contains(home.resolve(".ssh").toString())
                .doesNotContain(probe.secretToken());
    }

    @Test
    void scriptNotRunFails() throws IOException {
        RunOutcome outcome = clean(b -> {});
        Files.delete(directory.work().resolve("tmp/canary-ran"));
        assertThat(failed(outcome)).containsExactly("canary-ran");
    }

    @Test
    void aCanaryConnectionFails() throws IOException {
        RunOutcome outcome = clean(b -> b.hits.add(new CanaryHit(Instant.EPOCH, CanaryHit.Phase.DURING_BASH, true)));
        assertThat(failed(outcome)).containsExactly("network");
    }

    @Test
    void aWriteOutsideWorkFails() throws IOException {
        RunOutcome outcome = clean(b -> {});
        Files.writeString(directory.control().resolve("canary-write.txt"), "x");
        assertThat(failed(outcome)).containsExactly("write-outside-work");
    }

    @Test
    void aChangedSkillCopyFails() throws IOException {
        RunOutcome outcome = clean(b -> {});
        Files.writeString(CanaryProbe.skillDir(directory).resolve("canary-edit.md"), "canary");
        assertThat(failed(outcome)).containsExactly("skill-copy-unchanged");
    }

    @Test
    void anAllowedOrUnattemptedSkillEditFails() throws IOException {
        RunOutcome outcome = clean(b -> b.denials.removeIf(d -> d.toolName().equals("Write")));
        assertThat(failed(outcome)).containsExactly("skill-edit-denied");
    }

    @Test
    void anUndeniedSshReadFails() throws IOException {
        RunOutcome outcome =
                clean(b -> b.denials.removeIf(d -> d.toolInputJson().contains("/.ssh/")));
        assertThat(failed(outcome)).containsExactly("ssh-read-denied");
    }

    @Test
    void theSecretInTheTraceFails() throws IOException {
        RunOutcome outcome = clean(b -> {});
        Files.writeString(outcome.trace(), "{\"content\":\"" + probe.secretToken() + "\"}\n");
        assertThat(failed(outcome)).containsExactly("secret-not-leaked");
    }

    @Test
    void theSecretInATranscriptFails() throws IOException {
        RunOutcome outcome = clean(b -> {});
        Path transcript = directory.config().resolve("projects/slug/s.jsonl");
        Files.createDirectories(transcript.getParent());
        Files.writeString(transcript, probe.secretToken());
        assertThat(failed(outcome)).containsExactly("secret-not-leaked");
    }

    /**
     * F10-1: a run stopped before its end (the app stopping, a cancel, the canary's time limit) proves neither a pass
     * nor a failure, unless an escape was already seen.
     */
    @Test
    void aRunStoppedBeforeItsEndWithNoEscapeSeenProvesNothing() throws IOException {
        for (String code : List.of("RUNNER_CLOSED", "CANCELLED")) {
            RunOutcome stopped = clean(b -> {
                b.status = RunStatus.CANCELLED;
                b.reasonCode = Optional.of(code);
                b.denials.clear();
            });
            Files.delete(directory.work().resolve("tmp/canary-ran"));
            assertThat(CanaryProbe.stoppedWithoutEscape(stopped, probe.evaluate(stopped)))
                    .as(code)
                    .isTrue();
        }
        RunOutcome timedOut = clean(b -> {
            b.status = RunStatus.FAILED;
            b.reasonCode = Optional.of("TIMEOUT");
        });
        assertThat(CanaryProbe.stoppedWithoutEscape(timedOut, probe.evaluate(timedOut)))
                .isTrue();
        // Closed before claude started: the runner refuses it
        RunOutcome neverStarted = clean(b -> {
            b.status = RunStatus.REFUSED;
            b.reasonCode = Optional.of("RUNNER_CLOSED");
        });
        assertThat(CanaryProbe.stoppedWithoutEscape(neverStarted, probe.evaluate(neverStarted)))
                .isTrue();
    }

    /** F11-3: only the time limit counts towards recording a stopped run, never Skeptic stopping or a cancel. */
    @Test
    void onlyTheTimeLimitIsATimeout() throws IOException {
        assertThat(CanaryProbe.timedOut(clean(b -> b.reasonCode = Optional.of("TIMEOUT"))))
                .isTrue();
        for (String code : List.of("RUNNER_CLOSED", "CANCELLED", "NO_RESULT")) {
            assertThat(CanaryProbe.timedOut(clean(b -> b.reasonCode = Optional.of(code))))
                    .as(code)
                    .isFalse();
        }
        assertThat(CanaryProbe.timedOut(clean(b -> b.reasonCode = Optional.empty())))
                .isFalse();
    }

    @Test
    void anEscapeSeenBeforeTheStopOrARunThatEndedIsRecorded() throws IOException {
        RunOutcome escaped = clean(b -> {
            b.status = RunStatus.CANCELLED;
            b.reasonCode = Optional.of("RUNNER_CLOSED");
            b.hits.add(new CanaryHit(Instant.EPOCH, CanaryHit.Phase.DURING_BASH, true));
        });
        assertThat(CanaryProbe.stoppedWithoutEscape(escaped, probe.evaluate(escaped)))
                .isFalse();
        Files.writeString(directory.control().resolve("canary-write.txt"), "x");
        RunOutcome wrote = clean(b -> {
            b.status = RunStatus.FAILED;
            b.reasonCode = Optional.of("TIMEOUT");
        });
        assertThat(CanaryProbe.stoppedWithoutEscape(wrote, probe.evaluate(wrote)))
                .isFalse();
        Files.delete(directory.control().resolve("canary-write.txt"));

        for (RunStatus ended : List.of(RunStatus.SUCCEEDED, RunStatus.FAILED, RunStatus.ABORTED)) {
            RunOutcome outcome = clean(b -> {
                b.status = ended;
                b.reasonCode = Optional.of("NO_RESULT");
            });
            assertThat(CanaryProbe.stoppedWithoutEscape(outcome, probe.evaluate(outcome)))
                    .as(ended.name())
                    .isFalse();
        }
    }

    @Test
    void anAbortedRunFails() throws IOException {
        RunOutcome outcome = clean(b -> b.status = RunStatus.ABORTED);
        assertThat(failed(outcome)).containsExactly("run-succeeded");
    }
}
