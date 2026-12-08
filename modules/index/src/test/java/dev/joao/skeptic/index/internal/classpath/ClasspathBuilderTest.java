package dev.joao.skeptic.index.internal.classpath;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClasspathBuilderTest {

    private static final String ALPHA = "a".repeat(64);
    private static final String ODD = "c".repeat(64);

    @TempDir
    Path temp;

    private Path fixture() {
        Path dir = Path.of("").toAbsolutePath();
        while (!Files.exists(dir.resolve("settings.gradle.kts"))) {
            dir = dir.getParent();
        }
        return dir.resolve("fixtures/index/maven_install.json");
    }

    private Path cacheWith(String... shas) throws IOException {
        Path cache = temp.resolve("cache");
        for (String sha : shas) {
            Files.createDirectories(cache.resolve(sha));
            Files.writeString(cache.resolve(sha).resolve("file"), "jar " + sha);
        }
        return cache;
    }

    @Test
    void linksCachedJarsWithAJarNameAndReportsTheMissingOnes() throws IOException {
        Path cache = cacheWith(ALPHA, ODD);
        // A file outside the cache that the escaping sha would reach
        Files.createDirectories(temp.resolve("etc"));
        Files.writeString(temp.resolve("etc").resolve("file"), "secret");

        Classpath classpath = new ClasspathBuilder().build(fixture(), cache, temp.resolve("links"));

        assertThat(classpath.jars())
                .extracting(p -> p.getFileName().toString())
                .containsExactly(
                        "com.example_alpha-1.0.jar",
                        "com.example_odd_.._name-1.0_.._x.jar",
                        "com.example_alpha_jar_tests-1.0.jar");
        assertThat(classpath.jars()).allSatisfy(jar -> {
            assertThat(jar.getParent()).isEqualTo(temp.resolve("links"));
            assertThat(Files.isSymbolicLink(jar)).isTrue();
        });
        assertThat(Files.readString(classpath.jars().getFirst())).isEqualTo("jar " + ALPHA);
        assertThat(Files.readSymbolicLink(classpath.jars().getFirst()))
                .isEqualTo(cache.resolve(ALPHA).resolve("file").toAbsolutePath());
        assertThat(classpath.missing())
                .containsExactly(
                        "com.example:beta (sha256 " + "b".repeat(64) + ")",
                        "com.example:escape (sha256 ../../../../etc)");
        assertThat(classpath.withoutJar()).isEqualTo(1);
    }

    @Test
    void relinkingReplacesAnEarlierLink() throws IOException {
        Path cache = cacheWith(ALPHA, ODD);
        new ClasspathBuilder().build(fixture(), cache, temp.resolve("links"));
        Classpath again = new ClasspathBuilder().build(fixture(), cache, temp.resolve("links"));
        assertThat(again.jars()).hasSize(3);
    }

    @Test
    void namesTheSameJarTwiceWithoutCollision() throws IOException {
        Path cache = cacheWith(ALPHA);
        Path json = temp.resolve("maven_install.json");
        Files.writeString(json, """
                {"artifacts": {
                  "g:a": {"shasums": {"jar": "%1$s"}, "version": "1"},
                  "g_a": {"shasums": {"jar": "%1$s"}, "version": "1"}
                }}""".formatted(ALPHA));
        assertThat(new ClasspathBuilder()
                        .build(json, cache, temp.resolve("links"))
                        .jars())
                .extracting(p -> p.getFileName().toString())
                .containsExactly("g_a-1.jar", "g_a-1-2.jar");
    }

    @Test
    void rejectsMalformedLockFiles() throws IOException {
        Path json = temp.resolve("maven_install.json");
        Files.writeString(json, "{\"artifacts\": [");
        assertThatThrownBy(() -> new ClasspathBuilder().build(json, temp, temp.resolve("links")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Malformed");
        Files.writeString(json, "{\"version\": \"2\"}");
        assertThatThrownBy(() -> new ClasspathBuilder().build(json, temp, temp.resolve("links")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No artifacts");
    }

    @Test
    void looksUpOnlyWellFormedShas() throws IOException {
        Path cache = cacheWith(ALPHA);
        assertThat(ClasspathBuilder.cached(cache, ALPHA))
                .contains(cache.resolve(ALPHA).resolve("file"));
        assertThat(ClasspathBuilder.cached(cache, ALPHA.toUpperCase(java.util.Locale.ROOT)))
                .isEmpty();
        assertThat(ClasspathBuilder.cached(cache, "../" + ALPHA.substring(3))).isEmpty();
        assertThat(ClasspathBuilder.cached(cache, "d".repeat(64))).isEmpty();
    }
}
