package dev.joao.skeptic.findings.export;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Optional;

/**
 * Lints a review file. In the app this is {@code ReviewLint::lint}, which runs the skill's {@code review_lint.py}.
 *
 * @see dev.joao.skeptic.reviewfile.lint.ReviewLint#lint(Path, PrNumber, LocalDate, Optional)
 */
@FunctionalInterface
public interface ExportLint {
    /**
     * Lints {@code file} for {@code pr}.
     *
     * @param previous the file before the export, for the id-history rules (R040 to R043), or empty for
     *     {@code --no-previous}
     */
    LintResult lint(Path file, PrNumber pr, LocalDate skillVersion, Optional<Path> previous);
}
