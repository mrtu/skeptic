package dev.joao.skeptic.app.cli;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs {@code bin/skeptic} and the {@code ops/} scripts as the user would, in a clean environment: only
 * {@code PATH}, {@code HOME} (a temporary directory, never the real one), a UTF-8 locale and what the test adds.
 * Nothing from the developer's environment (proxies, {@code SKEPTIC_*}) leaks in.
 */
final class Shell {

    static final Path REPO = repo();

    private final Path home;
    private final Map<String, String> env = new HashMap<>();

    Shell(Path home) {
        this.home = home;
        env.put("PATH", System.getenv().getOrDefault("PATH", "/usr/bin:/bin"));
        env.put("HOME", home.toString());
        env.put("LANG", "en_US.UTF-8");
        env.put("LC_ALL", "en_US.UTF-8");
    }

    Path home() {
        return home;
    }

    Shell env(String name, String value) {
        env.put(name, value);
        return this;
    }

    Shell port(int port) {
        return env("SKEPTIC_PORT", Integer.toString(port));
    }

    /** {@code bin/skeptic} with these arguments. */
    Result skeptic(String... args) {
        List<String> command = new ArrayList<>();
        command.add(REPO.resolve("bin/skeptic").toString());
        command.addAll(List.of(args));
        return run(command);
    }

    Result run(List<String> command) {
        ProcessSpec spec = ProcessSpec.of(command)
                .in(home)
                .env(Map.copyOf(env))
                .cleanEnvironment()
                .timeout(Duration.ofSeconds(60))
                .build();
        ProcessResult result = ProcessRunners.jdk().run(spec);
        if (result.timedOut()) {
            throw new AssertionError("timed out: " + command + "\n" + result.stdoutText() + result.stderrText());
        }
        return new Result(result.exitCode(), result.stdoutText(), result.stderrText());
    }

    /** What a run printed and how it exited. */
    record Result(int exit, String out, String err) {
        String all() {
            return out + err;
        }

        @Override
        public String toString() {
            return "exit " + exit + "\n--- stdout\n" + out + "--- stderr\n" + err;
        }
    }

    static Path tempDir(String prefix) {
        try {
            return Files.createTempDirectory(prefix).toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path repo() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.isRegularFile(dir.resolve("settings.gradle.kts"))
                    && Files.isRegularFile(dir.resolve("bin/skeptic"))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException(
                "repository root not found above " + Path.of("").toAbsolutePath());
    }
}
