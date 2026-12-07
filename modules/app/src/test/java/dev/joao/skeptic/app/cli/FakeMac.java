package dev.joao.skeptic.app.cli;

import dev.joao.skeptic.app.cli.Shell.Result;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A home directory for the {@code ops/} scripts: {@code HOME} in a temporary directory whose name needs XML and
 * shell escaping, a fake {@code launchctl} first on {@code PATH} that logs its calls, a fake {@code gradlew}
 * ({@code SKEPTIC_GRADLEW}) that logs and fails, and {@code fixtures/workflows/claude} as {@code claude}. The real
 * launchd, {@code ~/.skeptic} and Gradle are never touched.
 *
 * <p>The fake {@code launchctl} keeps one agent's state. Variables make it misbehave as the real one can:
 * {@code FAKE_LAUNCHCTL_BOOTOUT_FAILS=1} fails every bootout and leaves the agent loaded,
 * {@code FAKE_LAUNCHCTL_EXIT_PRINTS=N} keeps a booted-out agent loaded for its next N {@code print} calls (a slow
 * exit), {@code FAKE_LAUNCHCTL_BOOTSTRAP_FAILS=N} fails the next N bootstraps (5, as launchctl does).
 */
final class FakeMac {

    final Path root;
    final Path home;
    final Path launchctlLog;
    final Path gradlewLog;
    final Shell shell;

    FakeMac() {
        root = Shell.tempDir("skeptic-ops");
        home = root.resolve("home & <me> 'x'");
        Path bin = root.resolve("bin");
        launchctlLog = root.resolve("launchctl.log");
        gradlewLog = root.resolve("gradlew.log");
        try {
            Files.createDirectories(home);
            Files.createDirectories(bin);
            Files.writeString(bin.resolve("launchctl"), LAUNCHCTL);
            // Not a link: the wrapper finds fake-claude next to its own path
            Files.writeString(
                    bin.resolve("claude"),
                    "#!/bin/sh\nexec '" + Shell.REPO.resolve("fixtures/workflows/claude") + "' \"$@\"\n");
            Files.writeString(
                    bin.resolve("gradlew"), "#!/bin/sh\necho \"gradlew $*\" >>'" + gradlewLog + "'\nexit 1\n");
            for (String tool : List.of("launchctl", "gradlew", "claude")) {
                Files.setPosixFilePermissions(bin.resolve(tool), PosixFilePermissions.fromString("rwxr-xr-x"));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String javaHome = System.getProperty("java.home");
        shell = new Shell(home)
                .env("PATH", bin + ":" + javaHome + "/bin:/usr/bin:/bin:/usr/sbin:/sbin")
                .env("JAVA_HOME", javaHome)
                .env("FAKE_LAUNCHCTL_LOG", launchctlLog.toString())
                .env("SKEPTIC_GRADLEW", bin.resolve("gradlew").toString());
    }

    /** The fake launchctl. State files sit next to the log: {@code .loaded}, {@code .exiting}, {@code .fails}. */
    private static final String LAUNCHCTL = """
            #!/bin/sh
            echo "launchctl $*" >>"$FAKE_LAUNCHCTL_LOG"
            state=$FAKE_LAUNCHCTL_LOG.loaded
            exiting=$FAKE_LAUNCHCTL_LOG.exiting
            fails=$FAKE_LAUNCHCTL_LOG.bootstrap-fails
            if [ -n "${FAKE_LAUNCHCTL_BOOTSTRAP_FAILS:-}" ] && [ ! -f "$fails" ]; then
                echo "$FAKE_LAUNCHCTL_BOOTSTRAP_FAILS" >"$fails"
            fi
            case $1 in
                print)
                    if [ -f "$exiting" ]; then
                        left=$(cat "$exiting")
                        if [ "$left" -gt 0 ]; then
                            echo $((left - 1)) >"$exiting"
                            printf '%s = {\n\tstate = exiting\n}\n' "$2"
                            exit 0
                        fi
                        rm -f "$exiting" "$state"
                    fi
                    if [ -f "$state" ]; then
                        printf '%s = {\n\tstate = running\n\tpid = 4242\n}\n' "$2"
                        exit 0
                    fi
                    echo "Could not find service in domain" >&2
                    exit 113
                    ;;
                bootstrap)
                    [ -f "$3" ] || exit 5
                    left=$(cat "$fails" 2>/dev/null || echo 0)
                    if [ "$left" -gt 0 ]; then
                        echo $((left - 1)) >"$fails"
                        echo "Bootstrap failed: 5: Input/output error" >&2
                        exit 5
                    fi
                    cp "$3" "$state"
                    ;;
                bootout)
                    if [ "${FAKE_LAUNCHCTL_BOOTOUT_FAILS:-0}" = 1 ]; then
                        echo "Boot-out failed: 5: Input/output error" >&2
                        exit 5
                    fi
                    if [ "${FAKE_LAUNCHCTL_EXIT_PRINTS:-0}" -gt 0 ]; then
                        echo "$FAKE_LAUNCHCTL_EXIT_PRINTS" >"$exiting"
                    else
                        rm -f "$state"
                    fi
                    ;;
                *)
                    exit 64
                    ;;
            esac
            """;

    Result install(String... args) {
        return script("ops/install.sh", args);
    }

    Result uninstall(String... args) {
        return script("ops/uninstall.sh", args);
    }

    Result script(String script, String... args) {
        List<String> command = new ArrayList<>();
        command.add(Shell.REPO.resolve(script).toString());
        command.addAll(List.of(args));
        return shell.run(command);
    }

    Path skeptic() {
        return home.resolve(".skeptic");
    }

    Path plist() {
        return home.resolve("Library/LaunchAgents/dev.joao.skeptic.plist");
    }

    /** The launchctl calls so far, with the user's id replaced by {@code UID}. */
    List<String> launchctlCalls() {
        return lines(launchctlLog).stream()
                .map(l -> l.replace("gui/" + uid() + "/", "gui/UID/").replace("gui/" + uid() + " ", "gui/UID "))
                .toList();
    }

    Optional<String> gradlewCalls() {
        return Files.exists(gradlewLog) ? Optional.of(read(gradlewLog)) : Optional.empty();
    }

    static String uid() {
        Result id = new Shell(Shell.tempDir("skeptic-uid")).run(List.of("id", "-u"));
        return id.out().strip();
    }

    static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> lines(Path file) {
        return Files.exists(file) ? read(file).lines().toList() : List.of();
    }
}
