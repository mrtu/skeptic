package dev.joao.skeptic.git.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class GitEnvTest {
    @Test
    void dropsInheritedGitVariablesAndKeepsTheRest() {
        Map<String, String> env = GitEnv.secure(Map.of(
                "GIT_DIR", "/evil",
                "git_work_tree", "/evil",
                "GIT_SSH_COMMAND", "touch /tmp/x",
                "GIT_CONFIG_GLOBAL", "/evil/config",
                "PATH", "/usr/bin",
                "HOME", "/home/u",
                "SSH_AUTH_SOCK", "/tmp/agent"));

        assertThat(env)
                .doesNotContainKeys("GIT_DIR", "git_work_tree", "GIT_SSH_COMMAND")
                .containsEntry("GIT_CONFIG_GLOBAL", "/dev/null")
                .containsEntry("GIT_CONFIG_NOSYSTEM", "1")
                .containsEntry("GIT_TERMINAL_PROMPT", "0")
                .containsEntry("GIT_ALLOW_PROTOCOL", "file:https:ssh")
                .containsEntry("PATH", "/usr/bin")
                .containsEntry("HOME", "/home/u")
                .containsEntry("SSH_AUTH_SOCK", "/tmp/agent");
    }
}
