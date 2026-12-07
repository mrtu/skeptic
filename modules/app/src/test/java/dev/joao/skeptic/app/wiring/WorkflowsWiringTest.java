package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.RecorderMain;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.wiring.GitWiring.MainCloneLocation;
import dev.joao.skeptic.workflows.sync.SyncSettings;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** How the sync settings come out of the properties: absolute CLI paths, the skill's scripts, the recorder. */
class WorkflowsWiringTest {

    @TempDir
    Path dir;

    @Test
    void findsTheFirstExecutableOnThePath() throws IOException {
        Path empty = Files.createDirectories(dir.resolve("empty"));
        Path notExecutable = file(dir.resolve("plain/gh"), "rw-r--r--");
        Path first = file(dir.resolve("first/gh"), "rwxr-xr-x");
        file(dir.resolve("second/gh"), "rwxr-xr-x");
        String path = String.join(
                File.pathSeparator,
                empty.toString(),
                notExecutable.getParent().toString(),
                "",
                first.getParent().toString(),
                dir.resolve("second").toString());

        assertThat(WorkflowsWiring.findExecutable("gh", path)).hasValue(first);
        assertThat(WorkflowsWiring.findExecutable("linear", path)).isEmpty();
        assertThat(WorkflowsWiring.findExecutable("gh", null)).isEmpty();
    }

    @Test
    void aConfiguredPathMustBeAnExecutableAndBecomesAbsolute() throws IOException {
        Path gh = file(dir.resolve("tools/gh"), "rwxr-xr-x");
        Path plain = file(dir.resolve("tools/plain"), "rw-r--r--");

        assertThat(WorkflowsWiring.resolve(gh.toString(), "gh", name -> Optional.empty()))
                .hasValue(gh);
        assertThat(WorkflowsWiring.resolve(dir.resolve("tools/../tools/gh").toString(), "gh", n -> Optional.empty()))
                .hasValue(gh);
        assertThat(WorkflowsWiring.resolve(plain.toString(), "gh", n -> Optional.empty()))
                .isEmpty();
        assertThat(WorkflowsWiring.resolve(dir.resolve("missing").toString(), "gh", n -> Optional.of(gh)))
                .as("a configured path is never replaced by a PATH search")
                .isEmpty();
        // A bare or absent name is looked up on PATH
        assertThat(WorkflowsWiring.resolve(null, "gh", name -> name.equals("gh") ? Optional.of(gh) : Optional.empty()))
                .hasValue(gh);
        assertThat(WorkflowsWiring.resolve(
                        "gh-2", "gh", name -> name.equals("gh-2") ? Optional.of(gh) : Optional.empty()))
                .hasValue(gh);
    }

    @Test
    void settingsNameTheAppsRecorderTheSkillScriptsAndTheMainClone() throws IOException {
        Path gh = file(dir.resolve("bin/gh"), "rwxr-xr-x");
        Path linear = file(dir.resolve("bin/linear"), "rwxr-xr-x");
        MainCloneLocation clone = new MainCloneLocation(dir.resolve("repo"), "https://github.com/example/repo");

        SyncSettings settings = WorkflowsWiring.syncSettings(
                        properties(new SkepticProperties.Sync(gh.toString(), linear.toString(), "custom.jar")), clone)
                .orElseThrow();

        assertThat(settings.ghPath()).isEqualTo(gh);
        assertThat(settings.linearPath()).hasValue(linear);
        assertThat(settings.skillScriptsDir()).isEqualTo(dir.resolve("skill/scripts"));
        assertThat(settings.githubRepoUrl()).isEqualTo("https://github.com/example/repo");
        assertThat(settings.mainClonePath()).isEqualTo(dir.resolve("repo"));
        assertThat(settings.runBaseDir()).isEqualTo(dir.resolve("runs"));
        assertThat(settings.javaExecutable())
                .isEqualTo(Path.of(System.getProperty("java.home"), "bin", "java"))
                .isAbsolute();
        assertThat(settings.recorderClasspath()).isEqualTo("custom.jar");
        assertThat(settings.recorderMainClass()).isEqualTo(RecorderMain.class.getName());

        SyncSettings defaults = WorkflowsWiring.syncSettings(
                        properties(new SkepticProperties.Sync(
                                gh.toString(), dir.resolve("none").toString(), null)),
                        clone)
                .orElseThrow();
        assertThat(defaults.linearPath()).isEmpty();
        assertThat(defaults.recorderClasspath()).isEqualTo(System.getProperty("java.class.path"));
    }

    /** X1: sync reads the previous review where reviews are promoted, so a re-review records rebase_check.sh. */
    @Test
    void syncReadsThePreviousReviewFromTheReviewsDirectory() throws IOException {
        Path gh = file(dir.resolve("bin/gh"), "rwxr-xr-x");
        MainCloneLocation clone = new MainCloneLocation(dir.resolve("repo"), SkepticProperties.NETSPRING_URL);
        SkepticProperties.Sync sync = new SkepticProperties.Sync(gh.toString(), null, null);

        assertThat(WorkflowsWiring.syncSettings(properties(new SkepticProperties.Git(null, null), sync), clone)
                        .orElseThrow()
                        .reviewsDir())
                .as("skeptic.corpus-dir when skeptic.review.reviews-dir is not set")
                .hasValue(dir.resolve("corpus"));
        SkepticProperties configured = properties(
                new SkepticProperties.Git(null, null),
                sync,
                new SkepticProperties.Review(
                        null,
                        null,
                        dir.resolve("reviews/../pr-analysis"),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null));
        assertThat(WorkflowsWiring.syncSettings(configured, clone).orElseThrow().reviewsDir())
                .hasValue(dir.resolve("pr-analysis"))
                .hasValue(configured.reviewsDir());
    }

    @Test
    void withoutGhThereAreNoSyncSettings() {
        assertThat(WorkflowsWiring.syncSettings(
                        properties(
                                new SkepticProperties.Sync(dir.resolve("no-gh").toString(), null, null)),
                        new MainCloneLocation(dir.resolve("repo"), SkepticProperties.NETSPRING_URL)))
                .isEmpty();
    }

    @Test
    void theMainCloneDefaultsToTheDataDirectory() {
        GitWiring git = new GitWiring();
        assertThat(git.mainCloneLocation(properties(new SkepticProperties.Git(null, null))))
                .isEqualTo(new MainCloneLocation(dir.resolve("data/repo"), SkepticProperties.NETSPRING_URL));
        assertThat(git.mainCloneLocation(
                        properties(new SkepticProperties.Git(dir.resolve("elsewhere"), "https://example.com/r"))))
                .isEqualTo(new MainCloneLocation(dir.resolve("elsewhere"), "https://example.com/r"));
    }

    private SkepticProperties properties(SkepticProperties.Sync sync) {
        return properties(new SkepticProperties.Git(null, null), sync);
    }

    private SkepticProperties properties(SkepticProperties.Git git) {
        return properties(git, new SkepticProperties.Sync(null, null, null));
    }

    private SkepticProperties properties(SkepticProperties.Git git, SkepticProperties.Sync sync) {
        return properties(
                git,
                sync,
                new SkepticProperties.Review(
                        null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                        null));
    }

    private SkepticProperties properties(
            SkepticProperties.Git git, SkepticProperties.Sync sync, SkepticProperties.Review review) {
        return new SkepticProperties(
                dir.resolve("data"),
                dir.resolve("runs"),
                dir.resolve("skill"),
                dir.resolve("corpus"),
                dir.resolve("netspring"),
                BigDecimal.TEN,
                Map.of(),
                new SkepticProperties.Security("default-src 'self'"),
                git,
                sync,
                SkepticProperties.Mcp.defaults(),
                review,
                new SkepticProperties.Vertex(null, null));
    }

    private static Path file(Path path, String permissions) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, "#!/bin/sh\n");
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
        return path;
    }
}
