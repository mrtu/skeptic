package dev.joao.skeptic.workflows.review;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Where the {@code sync} of a PR head left its replay data ({@code <sync run>/control/replay}, DESIGN §6.1). The
 * review copies it into its own run directory, where the {@code gh} and {@code linear} shims read it.
 */
@FunctionalInterface
public interface ReplaySource {
    Optional<Path> replayDirectory(PrNumber pr, CommitSha head);
}
