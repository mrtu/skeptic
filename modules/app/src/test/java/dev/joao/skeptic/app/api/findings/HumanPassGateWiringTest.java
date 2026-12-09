package dev.joao.skeptic.app.api.findings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** W-1: the app's gate is the findings module's linter probe, over the user's linter. */
class HumanPassGateWiringTest {

    @TempDir
    Path skill;

    /** A linter like the one before SKL-2: any {@code human pass} entry fails it. */
    private static final ExportLint BEFORE_SKL2 = (file, pr, version, previous) -> {
        String text;
        try {
            text = Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return text.contains("human pass")
                ? LintResult.failed(List.of(LintViolation.of("R050", 12, "unknown log entry kind")), "raw")
                : LintResult.passed("ok");
    };

    @Test
    void aLinterThatRejectsAHumanPassClosesEditsAndOneThatAcceptsItOpensThem() throws IOException {
        Path script = Files.createDirectories(skill.resolve("scripts")).resolve("review_lint.py");
        Files.writeString(script, "# before SKL-2");

        HumanPassGate closed = gate(FindingsModule.linterProbe(BEFORE_SKL2, script));
        assertThat(closed.refusal())
                .hasValueSatisfying(reason -> assertThat(reason).startsWith(HumanPassGate.UNSUPPORTED));

        ExportLint after = (file, pr, version, previous) -> LintResult.passed("ok");
        HumanPassGate open = gate(FindingsModule.linterProbe(after, script));
        assertThat(open.refusal()).isEmpty();
    }

    @Test
    void aLinterThatCannotRunKeepsEditsOffAndSaysWhy() {
        HumanPassGate unknown =
                gate(() -> new LinterProbe.HumanPass(LinterProbe.Support.UNKNOWN, "python3 not found", ""));
        assertThat(unknown.refusal())
                .hasValueSatisfying(reason -> assertThat(reason).contains("could not be checked", "python3 not found"));
        assertThat(FindingsApiConfig.gate(LinterProbe.accepting().humanPass())).isEqualTo(Optional.empty());
    }

    /** F13-4: the gate says why the linter rejected a human pass, in the linter's own words, not a fixed sentence. */
    @Test
    void aRejectionCarriesTheLintErrors() {
        Optional<String> refusal = FindingsApiConfig.gate(new LinterProbe.HumanPass(
                LinterProbe.Support.REJECTED,
                "the linter rejects a human pass entry: R050: unknown log entry kind",
                "abc",
                List.of("R050: unknown log entry kind", "R051: <b>no</b> verdict")));
        assertThat(refusal)
                .hasValueSatisfying(reason -> assertThat(reason)
                        .startsWith(HumanPassGate.UNSUPPORTED)
                        .contains("R050: unknown log entry kind", "R051: <b>no</b> verdict"));

        Optional<String> noErrors = FindingsApiConfig.gate(new LinterProbe.HumanPass(
                LinterProbe.Support.REJECTED, "the linter rejects a human pass entry: exit 3", "abc"));
        assertThat(noErrors).hasValueSatisfying(reason -> assertThat(reason).contains("exit 3"));
    }

    /**
     * F13-4: the app's probe runs the linter off the request thread. While the linter hangs, the gate answers at once
     * that the linter is being probed, then the rejection once the probe ends.
     */
    @Test
    void theAppsProbeNeverMakesARequestWaitForTheLinter() throws Exception {
        Files.writeString(Files.createDirectories(skill.resolve("scripts")).resolve("review_lint.py"), "# hangs");
        CountDownLatch release = new CountDownLatch(1);
        ExportLint hanging = (file, pr, version, previous) -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return BEFORE_SKL2.lint(file, pr, version, previous);
        };
        HumanPassGate gate = gate(FindingsApiConfig.probe(hanging, skill, Clock.systemUTC()));

        for (int i = 0; i < 3; i++) {
            Optional<String> refusal = assertTimeoutPreemptively(Duration.ofSeconds(5), gate::refusal);
            assertThat(refusal).hasValueSatisfying(reason -> assertThat(reason).contains("being probed"));
        }
        release.countDown();
        long until = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        Optional<String> answered = gate.refusal();
        while (answered.orElse("").contains("being probed") && System.nanoTime() < until) {
            Thread.sleep(20);
            answered = gate.refusal();
        }
        assertThat(answered)
                .hasValueSatisfying(reason -> assertThat(reason)
                        .startsWith(HumanPassGate.UNSUPPORTED)
                        .contains("R050: unknown log entry kind"));
    }

    private static HumanPassGate gate(LinterProbe probe) {
        return () -> FindingsApiConfig.gate(probe.humanPass());
    }
}
