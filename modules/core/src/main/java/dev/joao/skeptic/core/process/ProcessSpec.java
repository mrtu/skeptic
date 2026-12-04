package dev.joao.skeptic.core.process;

import dev.joao.skeptic.core.model.Checks;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A process to run: an argument array (never a shell string), a working directory and an environment.
 *
 * @param environment variables to set. With {@code inheritEnvironment} false these are the whole
 *     environment, which is what sandboxed runs use
 * @param stdin bytes to write to standard input, then close it. Empty means stdin is closed at once
 * @param stdoutFile if present, redirect stdout to this file instead of capturing it
 * @param timeout for {@link ProcessRunner#run}: the process group is terminated when it expires
 */
public record ProcessSpec(
        List<String> command,
        Path workingDirectory,
        Map<String, String> environment,
        boolean inheritEnvironment,
        Optional<byte[]> stdin,
        Optional<Path> stdoutFile,
        Duration timeout) {
    public ProcessSpec {
        command = List.copyOf(command);
        environment = Map.copyOf(environment);
        Checks.require(!command.isEmpty(), "empty command");
        Checks.require(!timeout.isNegative() && !timeout.isZero(), "timeout must be positive");
    }

    public static Builder of(String... command) {
        return new Builder(List.of(command));
    }

    public static Builder of(List<String> command) {
        return new Builder(command);
    }

    /** The executable, the first element of the command. */
    public String executable() {
        return command.getFirst();
    }

    public static final class Builder {
        private final List<String> command;
        private Path workingDirectory = Path.of(".").toAbsolutePath().normalize();
        private Map<String, String> environment = Map.of();
        private boolean inheritEnvironment = true;
        private Optional<byte[]> stdin = Optional.empty();
        private Optional<Path> stdoutFile = Optional.empty();
        private Duration timeout = Duration.ofMinutes(5);

        private Builder(List<String> command) {
            this.command = command;
        }

        public Builder in(Path directory) {
            this.workingDirectory = directory;
            return this;
        }

        public Builder env(Map<String, String> environment) {
            this.environment = environment;
            return this;
        }

        /** Use only {@link #env} as the environment, nothing from Skeptic's own. */
        public Builder cleanEnvironment() {
            this.inheritEnvironment = false;
            return this;
        }

        public Builder stdin(byte[] bytes) {
            this.stdin = Optional.of(bytes.clone());
            return this;
        }

        /** Redirect stdout to a file instead of capturing it in memory. */
        public Builder stdoutToFile(Path file) {
            this.stdoutFile = Optional.of(file);
            return this;
        }

        public Builder timeout(Duration timeout) {
            this.timeout = timeout;
            return this;
        }

        public ProcessSpec build() {
            return new ProcessSpec(
                    command, workingDirectory, environment, inheritEnvironment, stdin, stdoutFile, timeout);
        }
    }
}
