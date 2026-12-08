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
 * @param stdin bytes to write to standard input, then close it. Empty means stdin is closed at once,
 *     unless {@code openStdin} is set
 * @param openStdin for {@link ProcessRunner#start} only: leave stdin open so the caller can write to it,
 *     for long-lived request and response processes such as {@code git cat-file --batch}
 * @param stdoutFile if present, write stdout to this file, replacing what it held, instead of capturing it
 * @param timeout for {@link ProcessRunner#run}: the process and its descendants are terminated when it expires
 * @param maxOutputBytes for {@link ProcessRunner#run}: the most bytes captured from each of stdout and stderr,
 *     {@link #DEFAULT_MAX_OUTPUT_BYTES} unless set. Once a stream would exceed it, the runner stops reading,
 *     terminates the process and its descendants and returns a result with {@link ProcessResult#truncated()} set, holding the
 *     first {@code maxOutputBytes} bytes of each stream. Output of exactly this size is not truncated. Stdout
 *     redirected to a file is capped by {@code maxFileBytes} instead. {@link ProcessRunner#start} ignores it: the
 *     caller reads the streams
 * @param maxFileBytes for {@link ProcessRunner#run} with a {@code stdoutFile}: the most bytes written to the file,
 *     {@link #DEFAULT_MAX_FILE_BYTES} unless set. Past it the process and its descendants are terminated as for
 *     {@code maxOutputBytes}, the file holds the first {@code maxFileBytes} bytes and the result is truncated
 */
public record ProcessSpec(
        List<String> command,
        Path workingDirectory,
        Map<String, String> environment,
        boolean inheritEnvironment,
        Optional<byte[]> stdin,
        boolean openStdin,
        Optional<Path> stdoutFile,
        Duration timeout,
        long maxOutputBytes,
        long maxFileBytes) {
    /** 64 MiB. */
    public static final long DEFAULT_MAX_OUTPUT_BYTES = 64L * 1024 * 1024;

    /** 1 GiB: a file holds more than memory should, but a runaway process must not fill the disk. */
    public static final long DEFAULT_MAX_FILE_BYTES = 1L << 30;

    /** The largest cap a runner can honour, since captured output is held in one array. */
    public static final long MAX_OUTPUT_BYTES_LIMIT = Integer.MAX_VALUE - 8;

    public ProcessSpec {
        command = List.copyOf(command);
        environment = Map.copyOf(environment);
        Checks.require(!command.isEmpty(), "empty command");
        Checks.require(!timeout.isNegative() && !timeout.isZero(), "timeout must be positive");
        Checks.require(!(openStdin && stdin.isPresent()), "openStdin and stdin bytes are exclusive");
        Checks.require(
                maxOutputBytes > 0 && maxOutputBytes <= MAX_OUTPUT_BYTES_LIMIT,
                "maxOutputBytes must be between 1 and " + MAX_OUTPUT_BYTES_LIMIT);
        Checks.require(maxFileBytes > 0, "maxFileBytes must be positive");
    }

    /** The spec before the file cap existed, with {@link #DEFAULT_MAX_FILE_BYTES}. */
    public ProcessSpec(
            List<String> command,
            Path workingDirectory,
            Map<String, String> environment,
            boolean inheritEnvironment,
            Optional<byte[]> stdin,
            boolean openStdin,
            Optional<Path> stdoutFile,
            Duration timeout,
            long maxOutputBytes) {
        this(
                command,
                workingDirectory,
                environment,
                inheritEnvironment,
                stdin,
                openStdin,
                stdoutFile,
                timeout,
                maxOutputBytes,
                DEFAULT_MAX_FILE_BYTES);
    }

    /** The spec before the output cap existed, with {@link #DEFAULT_MAX_OUTPUT_BYTES}. */
    public ProcessSpec(
            List<String> command,
            Path workingDirectory,
            Map<String, String> environment,
            boolean inheritEnvironment,
            Optional<byte[]> stdin,
            boolean openStdin,
            Optional<Path> stdoutFile,
            Duration timeout) {
        this(
                command,
                workingDirectory,
                environment,
                inheritEnvironment,
                stdin,
                openStdin,
                stdoutFile,
                timeout,
                DEFAULT_MAX_OUTPUT_BYTES);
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
        private boolean openStdin;
        private Optional<Path> stdoutFile = Optional.empty();
        private Duration timeout = Duration.ofMinutes(5);
        private long maxOutputBytes = DEFAULT_MAX_OUTPUT_BYTES;
        private long maxFileBytes = DEFAULT_MAX_FILE_BYTES;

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

        /** Keep stdin open after {@link ProcessRunner#start}. The caller writes to it and closes it. */
        public Builder openStdin() {
            this.openStdin = true;
            return this;
        }

        /** Write stdout to a file instead of capturing it in memory. See {@link ProcessSpec#maxFileBytes()}. */
        public Builder stdoutToFile(Path file) {
            this.stdoutFile = Optional.of(file);
            return this;
        }

        public Builder timeout(Duration timeout) {
            this.timeout = timeout;
            return this;
        }

        /** Caps each captured stream at {@code bytes}. See {@link ProcessSpec#maxOutputBytes()}. */
        public Builder maxOutputBytes(long bytes) {
            this.maxOutputBytes = bytes;
            return this;
        }

        /** Caps stdout written to a file at {@code bytes}. See {@link ProcessSpec#maxFileBytes()}. */
        public Builder maxFileBytes(long bytes) {
            this.maxFileBytes = bytes;
            return this;
        }

        public ProcessSpec build() {
            return new ProcessSpec(
                    command,
                    workingDirectory,
                    environment,
                    inheritEnvironment,
                    stdin,
                    openStdin,
                    stdoutFile,
                    timeout,
                    maxOutputBytes,
                    maxFileBytes);
        }
    }
}
