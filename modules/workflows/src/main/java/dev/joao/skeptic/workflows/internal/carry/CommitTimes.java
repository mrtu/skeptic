package dev.joao.skeptic.workflows.internal.carry;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.workflows.internal.sync.ScriptEnvironment;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * When a commit was committed, with its own offset, read from a clone with {@code git show -s --format=%cI}: the
 * {@code Head committed} row of a carried review file.
 */
public final class CommitTimes implements Function<CommitSha, Optional<OffsetDateTime>> {
    private final ProcessRunner runner;
    private final Path clone;
    private final Map<String, String> environment;

    public CommitTimes(ProcessRunner runner, Path clone, Map<String, String> inherited) {
        this.runner = runner;
        this.clone = clone;
        this.environment = ScriptEnvironment.forGit(inherited);
    }

    /** Empty when the clone has no such commit or git fails. */
    @Override
    public Optional<OffsetDateTime> apply(CommitSha commit) {
        ProcessResult result = runner.run(
                ProcessSpec.of(List.of("git", "show", "--no-patch", "--format=%cI", commit.hex() + "^{commit}", "--"))
                        .in(clone)
                        .env(environment)
                        .cleanEnvironment()
                        .timeout(Duration.ofSeconds(30))
                        .build());
        if (!result.succeeded()) {
            return Optional.empty();
        }
        try {
            return Optional.of(OffsetDateTime.parse(result.stdoutText().strip()));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }
}
