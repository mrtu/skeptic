package dev.joao.skeptic.findings.export;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The stand-in linter has R014, as {@code review_lint.py} does (THR review T2-1, X-1): the fixture the manifest says
 * fails R014 fails it here, and the files that pass the real linter pass it.
 */
class DocumentedRulesLintTest {
    private static final Path FIXTURES = Path.of("../../fixtures/review-files");

    private static String read(String name) throws IOException {
        return Files.readString(FIXTURES.resolve(name));
    }

    @Test
    void aWarningUnderBlockersFailsR014() throws IOException {
        assertThat(DocumentedRulesLint.check(read("FAIL_wrong_section.md"), PrNumber.of(101)))
                .filteredOn(v -> v.ruleId().equals("R014"))
                .extracting(LintViolation::message)
                .containsExactly("101-W1 sits under B but its id says W");
    }

    @Test
    void findingsUnderTheirLettersSectionsPassR014EvenWithAChangedSeverity() throws IOException {
        for (String passing : new String[] {"NO-ISSUE_pr_101_review.md", "NO-ISSUE_pr_102_severity_change.md"}) {
            int pr = passing.contains("102") ? 102 : 101;
            assertThat(DocumentedRulesLint.check(read(passing), PrNumber.of(pr)))
                    .as(passing)
                    .noneMatch(v -> v.ruleId().equals("R014"));
        }
    }

    @Test
    void aFindingUnderNoSeverityHeadingFailsR014() {
        String text = """
                ## Findings

                ##### 101-W1 - Loose
                - **Where:** `A.java:1`

                ## Review log
                """;

        assertThat(DocumentedRulesLint.check(text + "\n## Not verified\n", PrNumber.of(101)))
                .filteredOn(v -> v.ruleId().equals("R014"))
                .extracting(LintViolation::message)
                .containsExactly("101-W1 is not under a severity heading");
    }
}
