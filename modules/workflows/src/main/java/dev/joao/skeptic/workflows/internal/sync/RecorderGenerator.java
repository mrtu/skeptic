package dev.joao.skeptic.workflows.internal.sync;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.workflows.sync.SyncSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

/**
 * Generates recorder executables for {@code gh} and {@code linear} into the sync bin directory.
 *
 * <p>Each executable is a shell wrapper that invokes the recorder launcher
 * with the real CLI path and replay directory injected.
 */
public final class RecorderGenerator {

    private final SyncSettings settings;
    private final Path replayDir;

    public RecorderGenerator(SyncSettings settings, Path replayDir) {
        this.settings = settings;
        this.replayDir = replayDir;
    }

    /**
     * Generates {@code gh} and {@code linear} recorder executables into the given directory.
     *
     * @param binDir the directory where executables are written (e.g. {@code <run>/control/bin})
     */
    public void generate(Path binDir) {
        try {
            Files.createDirectories(binDir);
            Files.createDirectories(replayDir);

            generateRecorder(binDir.resolve("gh"), "gh", settings.ghPath().toString());
            if (settings.linearPath().isPresent()) {
                generateRecorder(
                        binDir.resolve("linear"),
                        "linear",
                        settings.linearPath().get().toString());
            }
        } catch (IOException e) {
            throw new InfrastructureException("failed to generate recorder executables", e);
        }
    }

    private void generateRecorder(Path executablePath, String cli, String realPath) throws IOException {
        // Quote a string for use in a shell script by wrapping it in single quotes
        // and escaping any single quotes within it
        String quotedJava = shellQuote(settings.javaExecutable().toString());
        String quotedClasspath = shellQuote(settings.recorderClasspath());
        String quotedMainClass = shellQuote(settings.recorderMainClass());
        String quotedCli = shellQuote(cli);
        String quotedRealPath = shellQuote(realPath);
        String quotedReplayDir = shellQuote(replayDir.toString());

        String script = String.format(
                """
                #!/bin/sh
                # Generated recorder for %s
                # Real CLI: %s
                # Replay dir: %s

                exec %s -cp %s %s \\
                    --cli %s \\
                    --real-path %s \\
                    --replay-dir %s \\
                    -- "$@"
                """,
                cli,
                realPath,
                replayDir,
                quotedJava,
                quotedClasspath,
                quotedMainClass,
                quotedCli,
                quotedRealPath,
                quotedReplayDir);

        Files.writeString(executablePath, script);

        // Make executable
        Set<PosixFilePermission> perms = Set.of(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
                PosixFilePermission.GROUP_READ,
                PosixFilePermission.GROUP_EXECUTE,
                PosixFilePermission.OTHERS_READ,
                PosixFilePermission.OTHERS_EXECUTE);
        Files.setPosixFilePermissions(executablePath, perms);
    }

    private static String shellQuote(String value) {
        // Single-quote the value and escape any single quotes within it
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
