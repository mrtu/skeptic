package dev.joao.skeptic.ai.runner;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/**
 * Where {@code claude} lives and the Vertex environment it runs with (DESIGN §1.7, §7.3).
 *
 * @param claudeExecutable absolute path of the {@code claude} binary. It is never looked up on {@code PATH}
 * @param home the user's home directory. {@code claude} needs {@code HOME} for Vertex credentials and to
 *     expand {@code ~} in the sandbox rules
 * @param vertexProject {@code skeptic.vertex.project}
 * @param vertexRegion {@code skeptic.vertex.region}
 * @param extraEnvironment extra variables, for tests (for example {@code FAKE_CLAUDE_SCENARIO}). They can't
 *     replace any variable the runner sets
 */
public record ClaudeSettings(
        Path claudeExecutable,
        Path home,
        String vertexProject,
        String vertexRegion,
        Map<String, String> extraEnvironment) {

    /** Variables the runner always sets. {@link #extraEnvironment} can't override them. */
    public static final Set<String> RESERVED_VARIABLES = Set.of(
            "CLAUDE_CONFIG_DIR",
            "CLAUDE_CODE_USE_VERTEX",
            "ANTHROPIC_VERTEX_PROJECT_ID",
            "CLOUD_ML_REGION",
            "CLAUDE_CODE_DISABLE_CLAUDE_MDS",
            "PATH",
            "REVIEWS_DIR",
            "TMPDIR",
            "GIT_CONFIG_GLOBAL",
            "HOME",
            "SKEPTIC_CANARY_PORT");

    public ClaudeSettings {
        extraEnvironment = Map.copyOf(extraEnvironment);
        if (!claudeExecutable.isAbsolute()) {
            throw new IllegalArgumentException("claudeExecutable must be absolute: " + claudeExecutable);
        }
        if (!home.isAbsolute()) {
            throw new IllegalArgumentException("home must be absolute: " + home);
        }
        for (String key : extraEnvironment.keySet()) {
            if (RESERVED_VARIABLES.contains(key)) {
                throw new IllegalArgumentException("extraEnvironment can't set " + key);
            }
        }
    }

    /** The real Vertex settings, with no extra variables. */
    public static ClaudeSettings vertex(Path claudeExecutable, Path home, String vertexProject, String vertexRegion) {
        return new ClaudeSettings(claudeExecutable, home, vertexProject, vertexRegion, Map.of());
    }
}
