package dev.joao.skeptic.workflows.internal.sync;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.workflows.sync.SyncSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Optional;
import java.util.Set;

/**
 * Generates recorder executables for {@code gh} and {@code linear} into the sync bin directory.
 *
 * <p>Each executable is a shell wrapper that invokes the recorder launcher with the real CLI path and replay
 * directory injected. Both are always generated (W3): a CLI with no configured path gets a stub that refuses every
 * call, so a script can never reach an installed copy further down {@code PATH}.
 */
public final class RecorderGenerator {

    static final String REFUSED_PREFIX = "skeptic: not configured for sync, refused: ";

    private static final Set<PosixFilePermission> EXECUTABLE = Set.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE,
            PosixFilePermission.OWNER_EXECUTE,
            PosixFilePermission.GROUP_READ,
            PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_READ,
            PosixFilePermission.OTHERS_EXECUTE);

    private final SyncSettings settings;
    private final Path replayDir;

    public RecorderGenerator(SyncSettings settings, Path replayDir) {
        this.settings = settings;
        this.replayDir = replayDir;
    }

    /**
     * Generates {@code gh} and {@code linear} executables into the given directory.
     *
     * @param binDir the sync-only directory the executables are written to ({@code <run>/sync/bin})
     */
    public void generate(Path binDir) {
        try {
            Files.createDirectories(binDir);
            Files.createDirectories(replayDir);
            write(binDir.resolve("gh"), "gh", Optional.of(settings.ghPath()));
            write(binDir.resolve("linear"), "linear", settings.linearPath());
        } catch (IOException e) {
            throw new InfrastructureException("failed to generate recorder executables", e);
        }
    }

    private void write(Path executable, String cli, Optional<Path> realPath) throws IOException {
        String script = realPath.map(path -> recorder(cli, path.toString())).orElseGet(() -> refusal(cli));
        Files.writeString(executable, script);
        Files.setPosixFilePermissions(executable, EXECUTABLE);
    }

    private String recorder(String cli, String realPath) {
        return String.format(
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
                comment(realPath),
                comment(replayDir.toString()),
                shellQuote(settings.javaExecutable().toString()),
                shellQuote(settings.recorderClasspath()),
                shellQuote(settings.recorderMainClass()),
                shellQuote(cli),
                shellQuote(realPath),
                shellQuote(replayDir.toString()));
    }

    private static String refusal(String cli) {
        return String.format("""
                #!/bin/sh
                # Generated stub for %s, which has no configured path: every call is refused and nothing runs
                printf '%%s' %s >&2
                for arg in "$@"; do printf ' %%s' "$arg" >&2; done
                printf '\\n' >&2
                exit 1
                """, cli, shellQuote(REFUSED_PREFIX + cli));
    }

    /** A value for a {@code #} comment line: quoted, and on one line whatever it holds. */
    static String comment(String value) {
        return shellQuote(value).replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r");
    }

    static String shellQuote(String value) {
        // Single-quote the value and escape any single quotes within it
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
