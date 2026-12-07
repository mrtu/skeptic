package dev.joao.skeptic.workflows.internal.sync;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Environments for the processes sync starts (DESIGN §14.1).
 *
 * <p>The skill scripts run outside the sandbox, so they get an environment built from an allow list instead of
 * Skeptic's own: no inherited {@code GIT_*}, {@code PYTHON*}, {@code BASH_ENV} or {@code LD_*} variable reaches them,
 * and {@code PATH} is the recorder directory followed by fixed system directories, never the user's.
 */
public final class ScriptEnvironment {

    /** Directories searched after the recorder directory, for {@code bash}, {@code jq}, {@code python3} and {@code git}. */
    static final List<String> SYSTEM_PATH =
            List.of("/opt/homebrew/bin", "/usr/local/bin", "/usr/bin", "/bin", "/usr/sbin", "/sbin");

    /**
     * Inherited variables a skill script or the real {@code gh} and {@code linear} behind the recorder may need: the
     * home directory and locale, the CLIs' own configuration and credentials, TLS and proxy settings, and the
     * skill's {@code REVIEWS_DIR}.
     */
    static final List<String> INHERITED = List.of(
            "HOME",
            "USER",
            "LOGNAME",
            "LANG",
            "LC_ALL",
            "LC_CTYPE",
            "TZ",
            "GH_TOKEN",
            "GITHUB_TOKEN",
            "GH_ENTERPRISE_TOKEN",
            "GITHUB_ENTERPRISE_TOKEN",
            "GH_HOST",
            "GH_CONFIG_DIR",
            "XDG_CONFIG_HOME",
            "XDG_DATA_HOME",
            "XDG_STATE_HOME",
            "XDG_CACHE_HOME",
            "LINEAR_API_KEY",
            "SSL_CERT_FILE",
            "SSL_CERT_DIR",
            "HTTPS_PROXY",
            "HTTP_PROXY",
            "NO_PROXY",
            "https_proxy",
            "http_proxy",
            "no_proxy",
            "REVIEWS_DIR");

    private ScriptEnvironment() {}

    /**
     * The whole environment of a skill script run, used with {@code cleanEnvironment()}.
     *
     * @param inherited Skeptic's environment, filtered through {@link #INHERITED}
     * @param recorderBin the directory holding the {@code gh} and {@code linear} recorders, first on {@code PATH}
     * @param tmpDir the script's {@code TMPDIR}, removed with the recorders
     */
    public static Map<String, String> forScripts(Map<String, String> inherited, Path recorderBin, Path tmpDir) {
        Map<String, String> env = new HashMap<>();
        for (String name : INHERITED) {
            String value = inherited.get(name);
            if (value != null) {
                env.put(name, value);
            }
        }
        env.put("PATH", recorderBin + ":" + String.join(":", SYSTEM_PATH));
        env.put("TMPDIR", tmpDir.toString());
        // Python never imports from the working directory or the user's site-packages (W1 defence in depth: the
        // recording clone has no checkout, so there is nothing to import from anyway). Python before 3.11 ignores
        // PYTHONSAFEPATH, which is why the empty working tree is the primary defence.
        env.put("PYTHONSAFEPATH", "1");
        env.put("PYTHONNOUSERSITE", "1");
        env.put("PYTHONDONTWRITEBYTECODE", "1");
        env.putAll(isolatedGit());
        // The refs are pinned: a script's own `git fetch` must fail locally instead of reaching the network
        env.put("GIT_ALLOW_PROTOCOL", "file");
        return Map.copyOf(env);
    }

    /**
     * The whole environment of a git call made by sync itself, like {@code GitEnv.secure()} in {@code git}: Skeptic's
     * environment without {@code GIT_*} variables, isolated from global and system config, with no prompts and no
     * command-running transports.
     */
    public static Map<String, String> forGit(Map<String, String> inherited) {
        Map<String, String> env = new HashMap<>();
        inherited.forEach((name, value) -> {
            if (!name.toUpperCase(Locale.ROOT).startsWith("GIT_")) {
                env.put(name, value);
            }
        });
        env.putAll(isolatedGit());
        env.put("GIT_ALLOW_PROTOCOL", "file:https:ssh");
        return Map.copyOf(env);
    }

    private static Map<String, String> isolatedGit() {
        return Map.of("GIT_CONFIG_GLOBAL", "/dev/null", "GIT_CONFIG_NOSYSTEM", "1", "GIT_TERMINAL_PROMPT", "0");
    }
}
