package dev.joao.skeptic.git.internal;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Standard git environment for security (DESIGN §14, §15). */
public final class GitEnv {
    private GitEnv() {}

    /**
     * The whole environment for a git call, used with {@code cleanEnvironment()}: Skeptic's own environment without
     * any {@code GIT_*} variable (which could redirect the repository, config or helpers), plus isolation from global
     * and system config and no terminal prompts. {@code PATH}, {@code HOME} and {@code SSH_AUTH_SOCK} survive, so
     * fetches over SSH still work.
     */
    public static Map<String, String> secure() {
        return secure(System.getenv());
    }

    static Map<String, String> secure(Map<String, String> inherited) {
        Map<String, String> env = new HashMap<>();
        inherited.forEach((k, v) -> {
            if (!k.toUpperCase(Locale.ROOT).startsWith("GIT_")) {
                env.put(k, v);
            }
        });
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_CONFIG_NOSYSTEM", "1");
        env.put("GIT_TERMINAL_PROMPT", "0");
        // No ext:: or other command-running transports, whatever the URL says
        env.put("GIT_ALLOW_PROTOCOL", "file:https:ssh");
        return Map.copyOf(env);
    }
}
