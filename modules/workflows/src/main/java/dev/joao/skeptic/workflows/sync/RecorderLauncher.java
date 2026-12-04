package dev.joao.skeptic.workflows.sync;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.joao.skeptic.ai.replay.Recorder;
import dev.joao.skeptic.core.process.ProcessRunner;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Java entry point for the recorder executables generated into the run directory.
 *
 * <p>Invoked from a shell wrapper (the actual {@code gh} or {@code linear} in {@code control/bin}),
 * this wires a {@link ProcessRunner} into {@link Recorder} and executes a CLI call,
 * recording it if allowed or refusing it otherwise.
 *
 * <p>Arguments:
 * <ol>
 *   <li>{@code --cli} - "gh" or "linear"
 *   <li>{@code --real-path} - absolute path to the real CLI
 *   <li>{@code --replay-dir} - directory where replay JSONL and blobs are written
 *   <li>{@code --} - separator
 *   <li>CLI arguments
 * </ol>
 *
 * <p>Returns the recorded exit code, or 2 if arguments are invalid.
 */
public final class RecorderLauncher {

    private RecorderLauncher() {}

    /**
     * Runs the recorder with the given arguments, clock and process runner.
     *
     * @param args command-line arguments as described above
     * @param clock for timestamps
     * @param runner for executing the real CLI
     * @param stdin standard input stream
     * @param stdout standard output stream
     * @param stderr standard error stream
     * @return exit code (0 on success, 1 if refused, 2 if invalid arguments)
     */
    public static int run(
            String[] args,
            Clock clock,
            ProcessRunner runner,
            InputStream stdin,
            OutputStream stdout,
            OutputStream stderr) {
        if (args.length < 7
                || !args[0].equals("--cli")
                || !args[2].equals("--real-path")
                || !args[4].equals("--replay-dir")
                || !args[6].equals("--")) {
            try {
                stderr.write("usage: RecorderLauncher --cli CLI --real-path PATH --replay-dir DIR -- ARGV...\n"
                        .getBytes(UTF_8));
            } catch (IOException e) {
                // Best effort
            }
            return 2;
        }

        String cli = args[1];
        String realPath = args[3];
        Path replayDir = Paths.get(args[5]);

        List<String> argv = Arrays.asList(args).subList(7, args.length);

        Recorder recorder = new Recorder(runner, realPath, replayDir, clock);

        Recorder.RecordResult result = recorder.record(cli, argv, Optional.empty());

        try {
            stdout.write(result.stdout());
            stderr.write(result.stderr());
        } catch (IOException e) {
            // Best effort
        }

        return result.exitCode();
    }
}
