package dev.joao.skeptic.index.internal.classpath;

import java.nio.file.Path;
import java.util.List;

/**
 * The jars to bind against.
 *
 * @param jars linked jars with a {@code .jar} name, in {@code maven_install.json} order
 * @param missing artefacts with a jar sha256 that the Bazel cache doesn't hold, as {@code group:artifact (sha256 x)}
 * @param withoutJar artefacts with no jar at all, such as pom-only ones
 */
public record Classpath(List<Path> jars, List<String> missing, int withoutJar) {
    public Classpath {
        jars = List.copyOf(jars);
        missing = List.copyOf(missing);
    }
}
