package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static dev.joao.skeptic.findings.export.ExportFixture.recorded;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.reviewfile.edit.LogEntryKind;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A whole export, every edit kind at once, lints clean with the user's real {@code review_lint.py}, warnings included,
 * against the file it replaced. Tagged {@code skill}: a missing skill fails rather than skips.
 *
 * <p>The lint accepts {@code human pass} only once SKL-2 lands, so the same export is proved as a {@code re-review}
 * meanwhile, and the {@code human pass} case is disabled.
 */
@Tag("skill")
class ExportLintSkillTest {
    @TempDir
    Path dir;

    @Test
    void aWholeExportAsAReReviewLintsClean() {
        assertExportLintsClean(LogEntryKind.RE_REVIEW);
    }

    @Test
    @Disabled("SKL-2: review_lint.py accepts only 'initial review' and 're-review' until skill edit 2 (DESIGN §7.9)"
            + " adds 'human pass'. ExportTest checks the kind against the documented rules meanwhile")
    void aWholeExportAsAHumanPassLintsClean() {
        assertExportLintsClean(LogEntryKind.HUMAN_PASS);
    }

    /**
     * The probe's own file lints clean with the real linter, so the probe decides: accepted after SKL-2, rejected
     * before it (wave M2b review, W-1).
     */
    @Test
    void theLinterProbeDecidesAgainstTheRealLinter() {
        Path skill = skill();
        ReviewLint lint = new ReviewLint(skill, new JdkProcessRunner());

        LinterProbe.HumanPass result = dev.joao.skeptic.findings.FindingsModule.linterProbe(
                        lint::lint, skill.resolve("scripts/review_lint.py"))
                .humanPass();

        assertThat(result.support()).as(result.detail()).isNotEqualTo(LinterProbe.Support.UNKNOWN);
    }

    private static Path skill() {
        Path skill = Optional.ofNullable(System.getenv("SKEPTIC_SKILL_DIR"))
                .map(Path::of)
                .orElse(Path.of(System.getProperty("user.home"), ".claude-optz/skills/code-review"));
        assertThat(skill.resolve("scripts/review_lint.py")).isRegularFile();
        return skill;
    }

    private void assertExportLintsClean(LogEntryKind kind) {
        Path skill = skill();
        ReviewLint lint = new ReviewLint(skill, new JdkProcessRunner());

        try (ExportFixture f = new ExportFixture(dir)) {
            recorded(f.edits.voidFinding(f.key("301-S1"), "Strings are fine | here", "joao"));
            recorded(f.edits.changeSeverity(f.key("301-W2"), Severity.BLOCKER, "joao"));
            recorded(f.edits.editText(
                    f.key("301-W1"),
                    new EditPayload.Text(
                            Optional.of("Entries never expire"),
                            Optional.empty(),
                            Optional.of("Nothing evicts an entry, see 301-W2 too."),
                            Optional.empty(),
                            Optional.empty()),
                    "joao"));
            f.add(Severity.NIT, "Field name");
            FindingKey draft = f.draft("301-W8", Severity.WARNING, "Agent draft");
            recorded(f.edits.accept(draft, ExportFixture.text("Settings are read twice"), "joao"));

            ExportResult result = f.exporter(lint::lint).export(new ExportRequest(PR, f.reviewFile, f.job(), kind));

            assertThat(result).as(result.toString()).isInstanceOf(ExportResult.Exported.class);
            LintResult again = lint.lint(
                    f.reviewFile,
                    PR,
                    LocalDate.of(2026, 9, 9),
                    Optional.of(ExportFixture.FIXTURES.resolve(ExportFixture.CLEAN)));
            assertThat(again.violations()).as(again.rawOutput()).isEmpty();
            assertThat(f.fileText()).contains("##### 301-N1 - Field name", "##### 301-W4 - Settings are read twice");
        }
    }

    /**
     * A local adapter until {@code findings} has {@code cli} as a test dependency (requested in the FIN-3 report):
     * runs an argument array with no shell, as {@code ProcessRunners.jdk()} would. Test code only.
     */
    private static final class JdkProcessRunner implements ProcessRunner {
        @Override
        public ProcessResult run(ProcessSpec spec) {
            long started = System.nanoTime();
            try {
                Process process = Runtime.getRuntime().exec(spec.command().toArray(String[]::new));
                process.getOutputStream().close();
                byte[] out = process.getInputStream().readAllBytes();
                byte[] err = process.getErrorStream().readAllBytes();
                boolean finished = process.waitFor(spec.timeout().toMillis(), TimeUnit.MILLISECONDS);
                if (!finished) {
                    process.destroyForcibly();
                }
                return new ProcessResult(
                        finished ? process.exitValue() : 137,
                        out,
                        err,
                        Duration.ofNanos(System.nanoTime() - started),
                        !finished);
            } catch (IOException e) {
                throw new InfrastructureException("could not run " + spec.executable(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InfrastructureException("interrupted", e);
            }
        }

        @Override
        public RunningProcess start(ProcessSpec spec) {
            throw new UnsupportedOperationException("the lint only runs to completion");
        }
    }
}
