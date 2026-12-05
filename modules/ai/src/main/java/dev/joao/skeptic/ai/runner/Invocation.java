package dev.joao.skeptic.ai.runner;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * The exact process {@code claude} runs as: argument array, working directory and the whole environment.
 *
 * @param argv the command, starting with the absolute path of {@code claude}
 * @param workingDirectory {@code <run>/repo}
 * @param environment the complete environment. Nothing is inherited from Skeptic's own
 */
public record Invocation(List<String> argv, Path workingDirectory, Map<String, String> environment) {
    public Invocation {
        argv = List.copyOf(argv);
        environment = Map.copyOf(environment);
    }
}
