package dev.joao.skeptic.findings.draft;

import dev.joao.skeptic.core.model.PrNumber;
import java.util.Optional;

/**
 * The bytes of a PR's promoted review file, which the app finds in the reviews directory. The bytes are untrusted.
 * A file that cannot be read (several for one PR, a link) is the caller's to report, and may be thrown.
 */
@FunctionalInterface
public interface PromotedReviews {
    Optional<byte[]> read(PrNumber pr);
}
