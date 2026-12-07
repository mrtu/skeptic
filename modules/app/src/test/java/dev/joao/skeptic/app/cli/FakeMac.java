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
 * shell escaping, a fake {@code launchctl} first on {@code PATH} that logs its calls, and a fake {@code gradlew}
 * ({@code SKEPTIC_GRADLEW}) that logs and fails. The real launchd, {@code ~/.skeptic} and Gradle are never touched.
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
            Files.copy(
                    Shell.REPO.resolve("modules/app/src/test/resources/cli/fake-launchctl"), bin.resolve("launchctl"));
            Files.writeString(
                    bin.resolve("gradlew"), "#!/bin/sh\necho \"gradlew $*\" >>'" + gradlewLog + "'\nexit 1\n");
            for (String tool : List.of("launchctl", "gradlew")) {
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
