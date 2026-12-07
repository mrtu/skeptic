package dev.joao.skeptic.workflows.sync;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.workflows.internal.sync.ScriptEnvironment;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** W1, W7: the skill scripts get an environment from an allow list, never Skeptic's own. */
final class ScriptEnvironmentTest {

    private static final Path BIN = Path.of("/runs/job/sync/bin");
    private static final Path TMP = Path.of("/runs/job/sync/tmp");

    @Test
    void onlyAllowListedVariablesAreInherited() {
        Map<String, String> inherited = new HashMap<>();
        inherited.put("HOME", "/Users/me");
        inherited.put("GH_TOKEN", "t");
        inherited.put("LANG", "en_GB.UTF-8");
        inherited.put("GIT_DIR", "/elsewhere/.git");
        inherited.put("GIT_CONFIG_PARAMETERS", "'core.fsmonitor=evil'");
        inherited.put("PYTHONPATH", "/evil");
        inherited.put("PYTHONSTARTUP", "/evil/start.py");
        inherited.put("BASH_ENV", "/evil/env.sh");
        inherited.put("ENV", "/evil/env.sh");
        inherited.put("LD_PRELOAD", "/evil/lib.so");
        inherited.put("DYLD_INSERT_LIBRARIES", "/evil/lib.dylib");
        inherited.put("PATH", "/Users/me/bin:/usr/bin");
        inherited.put("TMPDIR", "/var/folders/x");

        Map<String, String> env = ScriptEnvironment.forScripts(inherited, BIN, TMP);

        assertThat(env)
                .containsEntry("HOME", "/Users/me")
                .containsEntry("GH_TOKEN", "t")
                .containsEntry("LANG", "en_GB.UTF-8")
                .doesNotContainKeys(
                        "GIT_DIR",
                        "GIT_CONFIG_PARAMETERS",
                        "PYTHONPATH",
                        "PYTHONSTARTUP",
                        "BASH_ENV",
                        "ENV",
                        "LD_PRELOAD",
                        "DYLD_INSERT_LIBRARIES");
    }

    @Test
    void pathIsTheRecordersThenFixedSystemDirectories() {
        Map<String, String> env = ScriptEnvironment.forScripts(Map.of("PATH", "/Users/me/bin:/evil"), BIN, TMP);

        assertThat(env.get("PATH"))
                .isEqualTo("/runs/job/sync/bin:/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin");
        assertThat(env.get("TMPDIR")).isEqualTo(TMP.toString());
    }

    @Test
    void anEmptyInheritedEnvironmentGivesNoNullValues() {
        Map<String, String> env = ScriptEnvironment.forScripts(Map.of(), BIN, TMP);

        assertThat(env.get("PATH")).doesNotContain("null");
        assertThat(env.values()).doesNotContain("null");
        assertThat(env).doesNotContainKey("HOME");
    }

    @Test
    void pythonAndGitAreIsolated() {
        Map<String, String> env = ScriptEnvironment.forScripts(Map.of(), BIN, TMP);

        assertThat(env)
                .containsEntry("PYTHONSAFEPATH", "1")
                .containsEntry("PYTHONNOUSERSITE", "1")
                .containsEntry("GIT_CONFIG_GLOBAL", "/dev/null")
                .containsEntry("GIT_CONFIG_NOSYSTEM", "1")
                .containsEntry("GIT_TERMINAL_PROMPT", "0")
                // the scripts' own git fetch must not reach the network: the refs are pinned
                .containsEntry("GIT_ALLOW_PROTOCOL", "file");
    }

    @Test
    void syncsOwnGitCallsDropInheritedGitVariables() {
        Map<String, String> env =
                ScriptEnvironment.forGit(Map.of("GIT_DIR", "/x", "git_exec_path", "/y", "HOME", "/Users/me"));

        assertThat(env)
                .doesNotContainKeys("GIT_DIR", "git_exec_path")
                .containsEntry("HOME", "/Users/me")
                .containsEntry("GIT_CONFIG_NOSYSTEM", "1")
                .containsEntry("GIT_ALLOW_PROTOCOL", "file:https:ssh");
    }
}
