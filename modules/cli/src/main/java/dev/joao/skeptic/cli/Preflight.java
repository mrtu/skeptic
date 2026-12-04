package dev.joao.skeptic.cli;

import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

/**
 * Pre-flight checks for external tools (gh, linear, ADC, claude) before starting a job.
 * Each check returns a typed result.
 */
public final class Preflight {
    private final ProcessRunner runner;

    public Preflight(ProcessRunner runner) {
        this.runner = runner;
    }

    /**
     * Checks if gh is authenticated by running `gh auth status`.
     */
    public GhAuthResult checkGhAuth(Path workingDirectory) {
        try {
            ProcessSpec spec = ProcessSpec.of("gh", "auth", "status")
                    .in(workingDirectory)
                    .timeout(Duration.ofSeconds(10))
                    .build();
            ProcessResult result = runner.run(spec);
            return new GhAuthResult(result.succeeded(), result.stdoutText(), result.stderrText());
        } catch (Exception e) {
            return new GhAuthResult(false, "", "gh not found or failed to run: " + e.getMessage());
        }
    }

    /**
     * Checks if the linear CLI is present by running `linear --version`.
     */
    public LinearPresenceResult checkLinearPresence(Path workingDirectory) {
        try {
            ProcessSpec spec = ProcessSpec.of("linear", "--version")
                    .in(workingDirectory)
                    .timeout(Duration.ofSeconds(10))
                    .build();
            ProcessResult result = runner.run(spec);
            return new LinearPresenceResult(
                    result.succeeded(),
                    result.succeeded() ? Optional.of(result.stdoutText().trim()) : Optional.empty());
        } catch (Exception e) {
            return new LinearPresenceResult(false, Optional.empty());
        }
    }

    /**
     * Checks ADC presence by running `gcloud auth application-default print-access-token` and checking exit code only.
     * Never reads the token value.
     */
    public AdcResult checkAdc(Path workingDirectory) {
        try {
            ProcessSpec spec = ProcessSpec.of("gcloud", "auth", "application-default", "print-access-token")
                    .in(workingDirectory)
                    .timeout(Duration.ofSeconds(10))
                    .build();
            ProcessResult result = runner.run(spec);
            return new AdcResult(result.succeeded());
        } catch (Exception e) {
            return new AdcResult(false);
        }
    }

    /**
     * Checks claude version against a minimum.
     */
    public ClaudeVersionResult checkClaudeVersion(Path workingDirectory, String minimumVersion) {
        try {
            ProcessSpec spec = ProcessSpec.of("claude", "--version")
                    .in(workingDirectory)
                    .timeout(Duration.ofSeconds(10))
                    .build();
            ProcessResult result = runner.run(spec);

            if (!result.succeeded()) {
                return new ClaudeVersionResult(false, Optional.empty(), minimumVersion);
            }

            String version = result.stdoutText().trim();
            boolean meetsMinimum = compareVersions(version, minimumVersion) >= 0;
            return new ClaudeVersionResult(meetsMinimum, Optional.of(version), minimumVersion);
        } catch (Exception e) {
            return new ClaudeVersionResult(false, Optional.empty(), minimumVersion);
        }
    }

    /**
     * Compares two semantic version strings. Returns -1 if v1 < v2, 0 if equal, 1 if v1 > v2.
     * Simplified version comparison that handles common formats.
     */
    private static int compareVersions(String v1, String v2) {
        // Remove any non-numeric prefix (e.g., "v" or "claude ")
        v1 = v1.replaceAll("^[^0-9]*", "");
        v2 = v2.replaceAll("^[^0-9]*", "");

        // Replace all separators with dots for simpler splitting
        v1 = v1.replace('-', '.');
        v2 = v2.replace('-', '.');

        // Manual split to avoid ErrorProne StringSplitter warnings
        java.util.List<String> parts1List = new java.util.ArrayList<>();
        int start = 0;
        while (start < v1.length()) {
            int dot = v1.indexOf('.', start);
            if (dot == -1) {
                parts1List.add(v1.substring(start));
                break;
            }
            parts1List.add(v1.substring(start, dot));
            start = dot + 1;
        }

        java.util.List<String> parts2List = new java.util.ArrayList<>();
        start = 0;
        while (start < v2.length()) {
            int dot = v2.indexOf('.', start);
            if (dot == -1) {
                parts2List.add(v2.substring(start));
                break;
            }
            parts2List.add(v2.substring(start, dot));
            start = dot + 1;
        }

        String[] parts1 = parts1List.toArray(new String[0]);
        String[] parts2 = parts2List.toArray(new String[0]);

        int length = Math.max(parts1.length, parts2.length);
        for (int i = 0; i < length; i++) {
            int p1 = i < parts1.length ? parseVersionPart(parts1[i]) : 0;
            int p2 = i < parts2.length ? parseVersionPart(parts2[i]) : 0;
            if (p1 != p2) {
                return Integer.compare(p1, p2);
            }
        }
        return 0;
    }

    private static int parseVersionPart(String part) {
        try {
            return Integer.parseInt(part);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Result of gh auth status check. */
    public record GhAuthResult(boolean authenticated, String stdout, String stderr) {}

    /** Result of linear presence check. */
    public record LinearPresenceResult(boolean present, Optional<String> version) {}

    /** Result of ADC check. */
    public record AdcResult(boolean configured) {}

    /** Result of claude version check. */
    public record ClaudeVersionResult(boolean meetsMinimum, Optional<String> actualVersion, String minimumVersion) {}
}
