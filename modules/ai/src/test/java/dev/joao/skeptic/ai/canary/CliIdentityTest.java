package dev.joao.skeptic.ai.canary;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.runner.Invocations;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The pre-flight key covers what the canary tests (wave 2b review, AI-4 A9). */
class CliIdentityTest {

    private static Map<String, byte[]> resources() throws Exception {
        Map<String, byte[]> out = new LinkedHashMap<>();
        for (String name : CliIdentity.KEYED_RESOURCES) {
            out.put(name, CliIdentity.keyedResource(name));
        }
        return out;
    }

    @Test
    void theKeyCoversTheTemplateTheCanaryScriptAndTheShim() throws Exception {
        assertThat(CliIdentity.KEYED_RESOURCES)
                .containsExactly("/ai/rundir/settings-template.json", "/ai/canary/canary.sh", "/ai/replay/shim.sh");
        String skeleton = CliIdentity.invocationSkeleton();
        String base = CliIdentity.key(resources(), skeleton);
        assertThat(base).isEqualTo(CliIdentity.preflightKey()).hasSize(64);

        for (String name : CliIdentity.KEYED_RESOURCES) {
            Map<String, byte[]> changed = resources();
            byte[] bytes = changed.get(name);
            byte[] edited = java.util.Arrays.copyOf(bytes, bytes.length + 1);
            edited[bytes.length] = ' ';
            changed.put(name, edited);
            assertThat(CliIdentity.key(changed, skeleton)).as(name).isNotEqualTo(base);
        }
    }

    @Test
    void theKeyCoversTheArgvSkeleton() throws Exception {
        String skeleton = CliIdentity.invocationSkeleton();
        assertThat(skeleton)
                .contains("arg\0--allowedTools\n")
                .contains("arg\0" + String.join(",", Invocations.TOOLS) + "\n")
                .contains("arg\0--permission-mode\n")
                .contains("env\0CLAUDE_CONFIG_DIR=");
        String base = CliIdentity.key(resources(), skeleton);
        String wider = skeleton.replace("arg\0Bash\n", "arg\0Bash\narg\0WebFetch\n");
        assertThat(wider).isNotEqualTo(skeleton);
        assertThat(CliIdentity.key(resources(), wider)).isNotEqualTo(base);
    }

    @Test
    void theKeyCoversTheWrapperClaudeStartsUnder() {
        // 2b A9 residual: the perl wrapper (setsid, watchdog, stdin) is part of what the canary run tested
        String skeleton = CliIdentity.invocationSkeleton();
        assertThat(skeleton)
                .startsWith("arg\0/usr/bin/perl\n")
                .contains("setsid")
                .contains("sysread(STDIN");
    }

    @Test
    void theOldNameReturnsTheKeyNotTheTemplateHashAlone() throws Exception {
        String templateOnly = HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(CliIdentity.keyedResource("/ai/rundir/settings-template.json")));
        assertThat(CliIdentity.settingsTemplateHash())
                .isEqualTo(CliIdentity.preflightKey())
                .isNotEqualTo(templateOnly);
    }
}
