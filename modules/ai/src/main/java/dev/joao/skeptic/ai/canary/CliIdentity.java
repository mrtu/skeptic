package dev.joao.skeptic.ai.canary;

import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What a pre-flight result is keyed by: the installed CLI version and the settings template hash. */
public final class CliIdentity {
    private static final Pattern VERSION = Pattern.compile("(\\d+\\.\\d+\\.\\d+)");

    private CliIdentity() {}

    /** {@code claude --version}, for example {@code 2.1.322}. Empty if it can't be run or parsed. */
    public static Optional<String> cliVersion(ProcessRunner processes, Path claudeExecutable, Path home) {
        ProcessResult result;
        try {
            result = processes.run(ProcessSpec.of(claudeExecutable.toString(), "--version")
                    .env(Map.of("HOME", home.toString(), "PATH", "/usr/bin:/bin"))
                    .cleanEnvironment()
                    .timeout(Duration.ofSeconds(30))
                    .build());
        } catch (RuntimeException e) {
            return Optional.empty();
        }
        if (!result.succeeded()) {
            return Optional.empty();
        }
        Matcher matcher = VERSION.matcher(result.stdoutText());
        return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /** SHA-256 of the bundled settings template {@code ai/rundir/settings-template.json}. */
    public static String settingsTemplateHash() {
        try (InputStream in = CliIdentity.class.getResourceAsStream("/ai/rundir/settings-template.json")) {
            if (in == null) {
                throw new IllegalStateException("settings template missing from the classpath");
            }
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(in.readAllBytes()));
        } catch (IOException | NoSuchAlgorithmException e) {
            throw new IllegalStateException("cannot hash the settings template", e);
        }
    }
}
