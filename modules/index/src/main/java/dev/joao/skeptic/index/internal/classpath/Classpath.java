package dev.joao.skeptic.index.internal.classpath;

import java.nio.file.Path;
import java.util.List;

/**
 * The jars to bind against.
 *
 * @param jars linked jars with a {@code .jar} name, in {@code maven_install.json} order
 * @param missing artefacts with a jar sha256 that the Bazel cache doesn't hold, as {@code group:artifact (sha256 x)},
 *     at most {@link ClasspathBuilder#MAX_MISSING} of them and then {@code and N more}
 * @param withoutJar artefacts with no jar at all, such as pom-only ones
 * @param overLimit cached jars left out because the classpath already held {@link ClasspathBuilder#MAX_JARS}
 */
public record Classpath(List<Path> jars, List<String> missing, int withoutJar, int overLimit) {
    public Classpath {
        jars = List.copyOf(jars);
        missing = List.copyOf(missing);
    }
}
