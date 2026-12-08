package dev.joao.skeptic.index;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;

/**
 * How {@link JavaIndexer} runs.
 *
 * @param workRoot where each run makes, and afterwards deletes, its working directory (classpath links, generated
 *     sources)
 * @param bazelCache the Bazel repository cache's {@code content_addressable/sha256} directory. Absent: bind against
 *     the JDK only
 * @param immutables the pinned processor. Absent: no generation, which costs netspring about 25 points of resolution
 * @param javac the javac executable for generation
 * @param javaRelease the Java level to bind and generate at, {@code 21} for netspring (DESIGN §9.2)
 * @param generationTimeout for each javac run
 */
public record IndexerConfig(
        Path workRoot,
        Optional<Path> bazelCache,
        Optional<ImmutablesProcessor> immutables,
        Path javac,
        String javaRelease,
        Duration generationTimeout) {

    /** Netspring's settings: JLS 21 and the pinned Immutables processor, with the running JDK's javac. */
    public static IndexerConfig netspring(Path workRoot, Path bazelCache) {
        return new IndexerConfig(
                workRoot,
                Optional.of(bazelCache),
                Optional.of(ImmutablesProcessor.NETSPRING),
                runningJavac(),
                "21",
                Duration.ofMinutes(5));
    }

    /** No classpath and no generation: the JDK only. For tests and plain Java trees. */
    public static IndexerConfig jdkOnly(Path workRoot) {
        return new IndexerConfig(
                workRoot, Optional.empty(), Optional.empty(), runningJavac(), "21", Duration.ofMinutes(5));
    }

    /** {@code javac} next to the running JVM. */
    public static Path runningJavac() {
        return Path.of(System.getProperty("java.home"), "bin", "javac");
    }
}
