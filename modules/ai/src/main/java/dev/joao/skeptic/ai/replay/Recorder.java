package dev.joao.skeptic.ai.replay;

import dev.joao.skeptic.ai.internal.replay.AllowListValidator;
import dev.joao.skeptic.ai.internal.replay.RecordKey;
import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Records CLI calls by validating them against the allow list, executing allowed calls via the real CLI, and writing
 * argv, stdout, stderr and exit code to replay JSONL files.
 *
 * <p>Design note: The recorder is invoked from a sh script. This keeps the allow-list logic in Java where it's tested,
 * avoids sh argument parsing pitfalls, and lets us share the JSONL writer with the test suite.
 *
 * <p>The launcher main that wires this with {@code ProcessRunners.jdk()} lives in {@code workflows} or {@code app} (WF-1).
 */
public final class Recorder {

    private static final String REFUSE_MESSAGE_PREFIX = "skeptic: recorder refused a non-read call: ";

    private final ProcessRunner processRunner;
    private final String realCliPath;
    private final Path replayDir;
    private final Clock clock;

    /**
     * @param processRunner the process runner to execute the real CLI
     * @param realCliPath absolute path to the real CLI executable
     * @param replayDir directory where replay JSONL files and blobs are stored (e.g. {@code <run>/control/replay})
     * @param clock for timestamps
     */
    public Recorder(ProcessRunner processRunner, String realCliPath, Path replayDir, Clock clock) {
        this.processRunner = processRunner;
        this.realCliPath = realCliPath;
        this.replayDir = replayDir;
        this.clock = clock;
    }

    /**
     * Records a CLI call. If allowed, executes it via the real CLI and records the result. If refused, records the
     * refusal.
     *
     * @param cli "gh" or "linear"
     * @param argv arguments after the executable name
     * @param stdin stdin bytes if the call reads stdin
     * @return the result with exit code, stdout and stderr
     */
    public RecordResult record(String cli, List<String> argv, Optional<byte[]> stdin) {
        return record(cli, argv, stdin.orElse(null));
    }

    private RecordResult record(String cli, List<String> argv, byte @Nullable [] stdin) {
        // Validate
        String error = validate(cli, argv);
        if (error != null) {
            return recordRefusal(cli, argv, stdin);
        }

        // Execute
        long startMs = clock.millis();

        List<String> command = new ArrayList<>();
        command.add(realCliPath);
        command.addAll(argv);

        ProcessSpec.Builder spec = ProcessSpec.of(command).timeout(Duration.ofMinutes(5));
        if (stdin != null && stdin.length > 0) {
            spec.stdin(stdin);
        }

        ProcessResult result = processRunner.run(spec.build());

        long durationMs = clock.millis() - startMs;

        // Record
        Path jsonlFile = replayDir.resolve(cli + ".jsonl");
        Path blobsDir = replayDir.resolve("blobs");

        try {
            RecordBody stdout = bodyWithBlobs(result.stdout(), blobsDir);
            RecordBody stderr = bodyWithBlobs(result.stderr(), blobsDir);

            RecordBody stdinBody = stdin != null && stdin.length > 0 ? RecordBody.of(stdin) : null;

            ReplayRecord record = ReplayRecord.builder()
                    .cli(cli)
                    .key(RecordKey.of(cli, argv, stdin))
                    .argv(argv)
                    .stdin(stdinBody)
                    .exit(result.exitCode())
                    .stdout(stdout)
                    .stderr(stderr)
                    .recordedAt(clock.instant())
                    .durationMs(durationMs)
                    .build();

            ReplayRecords.append(jsonlFile, record);

            return new RecordResult(result.exitCode(), result.stdout(), result.stderr(), false);

        } catch (IOException e) {
            throw new InfrastructureException("Failed to write replay record", e);
        }
    }

    private RecordResult recordRefusal(String cli, List<String> argv, byte @Nullable [] stdin) {
        byte[] stderrBytes = (REFUSE_MESSAGE_PREFIX + cli + " " + String.join(" ", argv) + "\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);

        Path jsonlFile = replayDir.resolve(cli + ".jsonl");

        ReplayRecord refused = ReplayRecord.builder()
                .cli(cli)
                .key(RecordKey.of(cli, argv, stdin))
                .argv(argv)
                .exit(1)
                .stdout(RecordBody.of(new byte[0]))
                .stderr(RecordBody.of(stderrBytes))
                .recordedAt(clock.instant())
                .durationMs(0)
                .refused(true)
                .build();

        ReplayRecords.append(jsonlFile, refused);

        return new RecordResult(1, new byte[0], stderrBytes, true);
    }

    private static @Nullable String validate(String cli, List<String> argv) {
        return switch (cli) {
            case "gh" -> AllowListValidator.validateGh(argv).orElse(null);
            case "linear" -> AllowListValidator.validateLinear(argv).orElse(null);
            default -> "unknown CLI: " + cli;
        };
    }

    private RecordBody bodyWithBlobs(byte[] bytes, Path blobsDir) throws IOException {
        RecordBody body = RecordBody.of(bytes);
        if (body.getBlobSha256().isPresent()) {
            // Write blob
            String sha256 = body.getBlobSha256().get();
            Path blobFile = blobsDir.resolve(sha256);
            Files.createDirectories(blobsDir);
            Files.write(blobFile, bytes);
        }
        return body;
    }

    /**
     * The result of recording a CLI call.
     *
     * @param exitCode the exit code from the CLI or 1 if refused
     * @param stdout stdout bytes
     * @param stderr stderr bytes
     * @param refused true if the call was refused by the allow list
     */
    @SuppressWarnings("ArrayRecordComponent")
    public record RecordResult(int exitCode, byte[] stdout, byte[] stderr, boolean refused) {
        public RecordResult {
            stdout = stdout.clone();
            stderr = stderr.clone();
        }

        @Override
        public byte[] stdout() {
            return stdout.clone();
        }

        @Override
        public byte[] stderr() {
            return stderr.clone();
        }
    }
}
