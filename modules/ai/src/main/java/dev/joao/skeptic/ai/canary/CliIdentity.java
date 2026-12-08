package dev.joao.skeptic.ai.canary;

import dev.joao.skeptic.ai.internal.runner.ProcessGroups;
import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.Invocation;
import dev.joao.skeptic.ai.runner.Invocations;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a pre-flight result is keyed by: the installed CLI version and the pre-flight key, a hash of everything the
 * canary tests that Skeptic ships (security review of AI-4, A9).
 */
public final class CliIdentity {
    private static final Pattern VERSION = Pattern.compile("(\\d+\\.\\d+\\.\\d+)");

    /** The resources the key covers, in order: settings template, canary script, replay shim (the per-run probe). */
    static final java.util.List<String> KEYED_RESOURCES =
            java.util.List.of("/ai/rundir/settings-template.json", "/ai/canary/canary.sh", "/ai/replay/shim.sh");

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

    /**
     * SHA-256 over the bundled settings template, the canary script, the replay shim and the argv and environment
     * skeleton of {@link Invocations} inside its {@link ProcessGroups} wrapper (every flag, with fixed placeholder
     * paths and values). A change to any of them,
     * such as a wider {@code --allowedTools}, closes the gate until the canary passes again.
     */
    public static String preflightKey() {
        try {
            java.util.LinkedHashMap<String, byte[]> resources = new java.util.LinkedHashMap<>();
            for (String name : KEYED_RESOURCES) {
                resources.put(name, resource(name));
            }
            return key(resources, invocationSkeleton());
        } catch (IOException e) {
            throw new IllegalStateException("cannot compute the pre-flight key", e);
        }
    }

    /** SHA-256 over each named resource (name, length, bytes) in order, then the skeleton. */
    static String key(Map<String, byte[]> resources, String skeleton) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        for (Map.Entry<String, byte[]> resource : resources.entrySet()) {
            digest.update(resource.getKey().getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(Long.toString(resource.getValue().length).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(resource.getValue());
        }
        digest.update(skeleton.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest.digest());
    }

    /** The bytes of a keyed resource: for tests, and for the canary to check its settings are the template. */
    static byte[] keyedResource(String name) throws IOException {
        return resource(name);
    }

    /**
     * The pre-flight key. The name is kept for its callers: it now covers more than the template (see
     * {@link #preflightKey()}), which is what the gate and the canary must agree on.
     */
    public static String settingsTemplateHash() {
        return preflightKey();
    }

    /** The argv and environment of a review with placeholder values, one element per line. */
    static String invocationSkeleton() {
        Path run = Path.of("/skeleton/run");
        RunDirectory directory = new RunDirectory(
                run.resolve("repo"),
                run.resolve("work"),
                run.resolve("config"),
                run.resolve("control"),
                run.resolve("control/settings.json"),
                run.resolve("control/mcp.json"),
                run.resolve("control/addendum.md"),
                run.resolve("work/review"),
                "skill-sha");
        ClaudeSettings settings = new ClaudeSettings(
                Path.of("/skeleton/claude"), Path.of("/skeleton/home"), "project", "region", Map.of());
        Invocation invocation = Invocations.build(
                settings, directory, "PROMPT", Optional.of("SESSION"), "MODEL", "EFFORT", BigDecimal.ONE, 1);
        StringBuilder out = new StringBuilder();
        // The wrapper claude starts under (setsid, watchdog, stdin) is part of what the canary run tested
        for (String arg : ProcessGroups.wrap(invocation.argv())) {
            out.append("arg\0").append(arg).append('\n');
        }
        for (Map.Entry<String, String> var : new TreeMap<>(invocation.environment()).entrySet()) {
            out.append("env\0")
                    .append(var.getKey())
                    .append('=')
                    .append(var.getValue())
                    .append('\n');
        }
        return out.toString();
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = CliIdentity.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IOException(name + " missing from the classpath");
            }
            return in.readAllBytes();
        }
    }
}
