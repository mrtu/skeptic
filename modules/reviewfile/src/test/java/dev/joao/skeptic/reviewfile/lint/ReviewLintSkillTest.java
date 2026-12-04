package dev.joao.skeptic.reviewfile.lint;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.PrNumber;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Runs the real {@code review_lint.py} over every entry in {@code fixtures/review-files/manifest.json} and
 * checks the outcome and the exact set of rule codes, warnings included. Tagged {@code skill}: asking for
 * it means the skill must be present, so a missing skill fails rather than skips.
 */
@Tag("skill")
class ReviewLintSkillTest {

    @Test
    void everyManifestEntryLintsAsExpected() throws Exception {
        Path skill = Optional.ofNullable(System.getenv("SKEPTIC_SKILL_DIR"))
                .map(Path::of)
                .orElse(Path.of(System.getProperty("user.home"), ".claude-optz/skills/code-review"));
        assertThat(skill.resolve("scripts/review_lint.py")).isRegularFile();

        Path fixtures = Path.of("../../fixtures/review-files").toAbsolutePath().normalize();
        JsonNode files = new ObjectMapper()
                .readTree(fixtures.resolve("manifest.json").toFile())
                .get("files");
        assertThat(files.size()).isGreaterThanOrEqualTo(10);

        ReviewLint lint = new ReviewLint(skill, ProcessRunners.jdk());
        List<String> mismatches = new ArrayList<>();
        for (JsonNode entry : files) {
            String path = entry.get("path").asString();
            List<String> args = new ArrayList<>();
            entry.get("lint_args").forEach(a -> args.add(a.asString()));

            PrNumber pr = PrNumber.of(Integer.parseInt(valueAfter(args, "--pr")));
            LocalDate version = LocalDate.parse(valueAfter(args, "--skill-version"));
            Optional<Path> previous = args.contains("--previous")
                    ? Optional.of(fixtures.resolve(valueAfter(args, "--previous")))
                    : Optional.empty();

            LintResult result = lint.lint(fixtures.resolve(path), pr, version, previous);

            String expected = entry.get("expected").asString();
            var expectedRules = new TreeSet<String>();
            entry.get("expected_rules").forEach(r -> expectedRules.add(r.asString()));
            var actualRules = new TreeSet<String>();
            result.violations().forEach(v -> actualRules.add(v.ruleId()));
            String actual = switch (result.outcome()) {
                case PASSED -> "pass";
                case FAILED -> "fail";
                case LINTER_ERROR -> "error";
            };
            if (!expected.equals(actual) || !expectedRules.equals(actualRules)) {
                mismatches.add(
                        path + ": expected " + expected + " " + expectedRules + ", got " + actual + " " + actualRules);
            }
        }
        assertThat(mismatches).isEmpty();
    }

    private static String valueAfter(List<String> args, String flag) {
        int i = args.indexOf(flag);
        assertThat(i).as("manifest lint_args has %s", flag).isNotNegative().isLessThan(args.size() - 1);
        return args.get(i + 1);
    }
}
