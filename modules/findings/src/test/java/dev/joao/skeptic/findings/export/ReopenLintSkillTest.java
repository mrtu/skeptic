package dev.joao.skeptic.findings.export;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Whether the user's real {@code review_lint.py}, run in place, accepts a closed finding id coming back into the
 * Findings section (finding-threads §3.3, Q4), as the export writes a reopen. Tagged {@code skill}: a missing skill
 * fails rather than skips. The answer is printed for the THR-2 report: it decides whether a reopen keeps its id or
 * is offered with a new one.
 */
@Tag("skill")
class ReopenLintSkillTest {

    @Test
    void theReopenProbeDecidesAgainstTheRealLinter() {
        Path skill = Optional.ofNullable(System.getenv("SKEPTIC_SKILL_DIR"))
                .map(Path::of)
                .orElse(Path.of(System.getProperty("user.home"), ".claude-optz/skills/code-review"));
        assertThat(skill.resolve("scripts/review_lint.py")).isRegularFile();
        ReviewLint lint = new ReviewLint(skill, new ExportLintSkillTest.JdkProcessRunner());

        LinterProbe.HumanPass answer = FindingsModule.reopenProbe(
                        lint::lint,
                        skill,
                        java.time.Clock.fixed(
                                java.time.Instant.parse("2026-12-11T00:00:00Z"), java.time.ZoneOffset.UTC),
                        Runnable::run)
                .sameId(Duration.ofMinutes(1));

        System.out.println("THR-2 reopen probe against the real linter: " + answer.support() + " - " + answer.detail());
        assertThat(answer.support()).as(answer.detail()).isNotEqualTo(LinterProbe.Support.UNKNOWN);
    }
}
