package dev.joao.skeptic.app.api.findings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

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

    /** The app's own probe ({@link FindingsApiConfig#probe}), waited for as a job would: no older probe form. */
    @Test
    void aLinterThatRejectsAHumanPassClosesEditsAndOneThatAcceptsItOpensThem() throws IOException {
        Path script = Files.createDirectories(skill.resolve("scripts")).resolve("review_lint.py");
        Files.writeString(script, "# before SKL-2");

        HumanPassGate closed = waited(FindingsApiConfig.probe(BEFORE_SKL2, skill, Clock.systemUTC()));
        assertThat(closed.refusal())
                .hasValueSatisfying(reason -> assertThat(reason).startsWith(HumanPassGate.UNSUPPORTED));

        ExportLint after = (file, pr, version, previous) -> LintResult.passed("ok");
        HumanPassGate open = waited(FindingsApiConfig.probe(after, skill, Clock.systemUTC()));
        assertThat(open.refusal()).isEmpty();
    }

    /**
     * F17-1: while the linter's answer is unknown (being probed, or not checked), the gate says so apart from its
     * text, so {@code /api/meta} can tell the UI to ask again. A known answer is not unknown.
     */
    @Test
    void anUnknownAnswerIsToldApartFromARejection() {
        HumanPassGate.State probing =
                FindingsApiConfig.state(new LinterProbe.HumanPass(LinterProbe.Support.UNKNOWN, "being probed", ""));
        assertThat(probing.unknown()).isTrue();
        assertThat(probing.refusal())
                .hasValueSatisfying(reason -> assertThat(reason).contains("being probed"));

        HumanPassGate.State rejected = FindingsApiConfig.state(
                new LinterProbe.HumanPass(LinterProbe.Support.REJECTED, "exit 3", "abc", List.of("R050: no")));
        assertThat(rejected.unknown()).isFalse();
        assertThat(rejected.refusal()).isPresent();

        HumanPassGate.State accepted =
                FindingsApiConfig.state(LinterProbe.accepting().humanPass());
        assertThat(accepted.unknown()).isFalse();
        assertThat(accepted.refusal()).isEmpty();
    }

    /**
     * Wave M3b review, N21-5: the gate the app builds ({@link FindingsApiConfig#humanPassGate}) says unknown while
     * its probe has no verdict. {@code HumanPassGate.state()}'s default never does, so a bean that lost its override
     * would never send {@code editsProbing}, with every other test green.
     */
    @Test
    void theAppsGateSaysUnknownWhileItsProbeHasNoVerdict() {
        LinterProbe probing = () -> new LinterProbe.HumanPass(LinterProbe.Support.UNKNOWN, "being probed", "");
        HumanPassGate gate = new FindingsApiConfig().humanPassGate(probing);

        assertThat(gate.state().unknown()).isTrue();
        assertThat(gate.state().refusal()).hasValueSatisfying(r -> assertThat(r).contains("being probed"));
        assertThat(new FindingsApiConfig()
                        .humanPassGate(LinterProbe.accepting())
                        .state())
                .isEqualTo(new HumanPassGate.State(Optional.empty(), false));
    }

    /** FIX-17: the linter's own text is cut in the gate, which every {@code /api/meta} answer carries. */
    @Test
    void aLongLinterAnswerIsCutInTheGateText() {
        List<String> errors = java.util.stream.IntStream.range(0, 200)
                .mapToObj(i -> "R0" + i + ": " + "x".repeat(200))
                .toList();
        Optional<String> rejected = FindingsApiConfig.gate(
                new LinterProbe.HumanPass(LinterProbe.Support.REJECTED, "rejected", "abc", errors));
        assertThat(rejected)
                .hasValueSatisfying(reason -> assertThat(reason)
                        .startsWith(HumanPassGate.UNSUPPORTED)
                        .endsWith(FindingsApiConfig.CUT)
                        .hasSizeLessThanOrEqualTo(
                                HumanPassGate.UNSUPPORTED.length() + FindingsApiConfig.LINTER_TEXT_MAX + 40));

        Optional<String> unknown =
                FindingsApiConfig.gate(new LinterProbe.HumanPass(LinterProbe.Support.UNKNOWN, "y".repeat(50_000), ""));
        assertThat(unknown)
                .hasValueSatisfying(reason -> assertThat(reason)
                        .endsWith(FindingsApiConfig.CUT)
                        .hasSizeLessThanOrEqualTo(FindingsApiConfig.LINTER_TEXT_MAX + 100));

        Optional<String> shortOne = FindingsApiConfig.gate(new LinterProbe.HumanPass(
                LinterProbe.Support.REJECTED, "rejected", "abc", List.of("R050: unknown log entry kind")));
        assertThat(shortOne).hasValueSatisfying(reason -> assertThat(reason).doesNotContain(FindingsApiConfig.CUT));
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

    /** The gate over the probe's answer once its run ends, as an export job waits for it. */
    private static HumanPassGate waited(LinterProbe probe) {
        return () -> FindingsApiConfig.gate(probe.humanPass(Duration.ofSeconds(30)));
    }
}
