package dev.joao.skeptic.app.api.findings;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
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
        assertThat(closed.refusal()).hasValue(HumanPassGate.UNSUPPORTED);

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

    private static HumanPassGate gate(LinterProbe probe) {
        return () -> FindingsApiConfig.gate(probe.humanPass());
    }
}
