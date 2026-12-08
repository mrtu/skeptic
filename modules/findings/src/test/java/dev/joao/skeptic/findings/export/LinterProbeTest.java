package dev.joao.skeptic.findings.export;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The linter capability probe (wave M2b review, W-1). */
class LinterProbeTest {
    @TempDir
    Path dir;

    /** Fails any file with a human pass entry, as review_lint.py does before SKL-2. Records what it was given. */
    private static final class BeforeSkl2 implements ExportLint {
        final List<String> seen = new ArrayList<>();

        @Override
        public LintResult lint(
                Path file,
                dev.joao.skeptic.core.model.PrNumber pr,
                java.time.LocalDate skill,
                java.util.Optional<Path> previous) {
            String text = read(file);
            seen.add(text);
            if (text.contains("- human pass @")) {
                return LintResult.failed(
                        List.of(LintViolation.of("R020", 1, "unknown log entry kind 'human pass'")), "R020");
            }
            return new DocumentedRulesLint().lint(file, pr, skill, previous);
        }
    }

    private Path script(String content) {
        try {
            return Files.writeString(dir.resolve("review_lint.py"), content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void aLinterThatAcceptsTheKindIsAccepted() {
        DocumentedRulesLint lint = new DocumentedRulesLint();
        LinterProbe probe = FindingsModule.linterProbe(lint, script("v1"));

        LinterProbe.HumanPass result = probe.humanPass();

        assertThat(result.support()).isEqualTo(LinterProbe.Support.ACCEPTED);
        assertThat(result.accepted()).isTrue();
        // The base first, then the base with a human pass entry, written as an export writes it
        assertThat(lint.seen).hasSize(2);
        assertThat(lint.seen.get(0)).doesNotContain("human pass");
        assertThat(lint.seen.get(1)).contains("### 2026-01-03 - human pass @ `1111111111` (skill 2026-01-01)");
    }

    @Test
    void aLinterThatRejectsTheKindIsRejectedWithItsErrors() {
        LinterProbe probe = FindingsModule.linterProbe(new BeforeSkl2(), script("v1"));

        LinterProbe.HumanPass result = probe.humanPass();

        assertThat(result.support()).isEqualTo(LinterProbe.Support.REJECTED);
        assertThat(result.accepted()).isFalse();
        assertThat(result.detail()).contains("R020: unknown log entry kind 'human pass'");
    }

    @Test
    void theAnswerIsCachedByTheScriptsHashAndAnEditedScriptIsProbedAgain() throws IOException {
        BeforeSkl2 lint = new BeforeSkl2();
        Path script = script("v1");
        LinterProbe probe = FindingsModule.linterProbe(lint, script);

        LinterProbe.HumanPass first = probe.humanPass();
        LinterProbe.HumanPass second = probe.humanPass();
        assertThat(second).isEqualTo(first);
        assertThat(lint.seen).hasSize(2);

        Files.writeString(script, "v2, after SKL-2");
        LinterProbe.HumanPass third = probe.humanPass();
        assertThat(lint.seen).hasSize(4);
        assertThat(third.scriptSha256()).isNotEqualTo(first.scriptSha256());
    }

    @Test
    void aLinterThatCannotRunIsUnknownAndProbedAgainNextTime() {
        int[] calls = {0};
        ExportLint broken = (file, pr, skill, previous) -> {
            calls[0]++;
            return LintResult.linterError("python3 not found");
        };
        LinterProbe probe = FindingsModule.linterProbe(broken, script("v1"));

        assertThat(probe.humanPass().support()).isEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(probe.humanPass().detail()).contains("python3 not found");
        assertThat(calls[0]).isEqualTo(2);
    }

    @Test
    void aLinterThatFailsTheProbesOwnBaseProvesNothing() {
        ExportLint failsEverything =
                (file, pr, skill, previous) -> LintResult.failed(List.of(LintViolation.of("R001", 1, "no")), "no");
        LinterProbe probe = FindingsModule.linterProbe(failsEverything, script("v1"));

        LinterProbe.HumanPass result = probe.humanPass();

        assertThat(result.support()).isEqualTo(LinterProbe.Support.UNKNOWN);
        assertThat(result.detail()).contains("without a human pass entry");
    }

    @Test
    void aMissingScriptIsUnknown() {
        LinterProbe probe = FindingsModule.linterProbe(new DocumentedRulesLint(), dir.resolve("missing.py"));

        assertThat(probe.humanPass().support()).isEqualTo(LinterProbe.Support.UNKNOWN);
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
