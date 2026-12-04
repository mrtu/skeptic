package dev.joao.skeptic.ai.internal.replay;

import dev.joao.skeptic.ai.replay.Recorder;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessRunner;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;

/**
 * Main entry point for the recorder. Invoked from the recorder sh script with the CLI name and argv.
 *
 * <p>This is a temporary implementation for AI-1 tests. The production launcher will live in workflows or app (WF-1).
 */
public final class RecorderMain {

    public static void main(String[] args) {
        if (args.length < 1) {
            System.err.println("usage: RecorderMain <cli> [argv...]");
            System.exit(2);
        }

        String cli = args[0];
        List<String> argv = Arrays.asList(args).subList(1, args.length);

        String realCliPath = System.getenv("SKEPTIC_REAL_" + cli.toUpperCase());
        if (realCliPath == null || realCliPath.isBlank()) {
            System.err.println("skeptic: SKEPTIC_REAL_" + cli.toUpperCase() + " not set");
            System.exit(2);
        }

        String runDirStr = System.getenv("SKEPTIC_RUN_DIR");
        if (runDirStr == null || runDirStr.isBlank()) {
            System.err.println("skeptic: SKEPTIC_RUN_DIR not set");
            System.exit(2);
        }

        Path runDir = Path.of(runDirStr);
        Path replayDir = runDir.resolve("control/replay");

        ProcessRunner processRunner = ProcessRunners.jdk();
        Recorder recorder = new Recorder(
                processRunner,
                realCliPath,
                replayDir,
                Clock.fixed(java.time.Instant.parse("2026-01-01T00:00:00Z"), java.time.ZoneOffset.UTC));

        // stdin is not supported in this version
        Recorder.RecordResult result = recorder.record(cli, argv, java.util.Optional.empty());

        System.out.write(result.stdout(), 0, result.stdout().length);
        System.err.write(result.stderr(), 0, result.stderr().length);
        System.exit(result.exitCode());
    }

    private RecorderMain() {}
}
