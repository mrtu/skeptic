package dev.joao.skeptic.workflows.internal.export;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The texts an export's events and reasons carry. */
class PrExportTest {

    @Test
    void aDiffUpToTheLimitIsKeptWholeAndALongerOneIsCut() {
        String atLimit = "d".repeat(PrExport.DIFF_LIMIT);

        assertThat(PrExport.cut(atLimit)).isEqualTo(atLimit);
        assertThat(PrExport.cut(atLimit + "xyz")).isEqualTo(atLimit + "\n[3 more characters cut]");
    }

    @Test
    void violationsNameTheRuleTheLineWhenKnownAndTheMessage() {
        assertThat(PrExport.violations(List.of(
                        LintViolation.of("R022", 40, "no row for 101-W1"),
                        LintViolation.of("R030", "no Not verified"))))
                .isEqualTo("R022 line 40: no row for 101-W1; R030: no Not verified");
    }
}
