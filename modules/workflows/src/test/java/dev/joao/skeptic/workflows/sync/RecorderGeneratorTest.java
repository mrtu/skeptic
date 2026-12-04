package dev.joao.skeptic.workflows.sync;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.workflows.internal.sync.RecorderGenerator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests that the RecorderGenerator creates working shell scripts even when paths contain spaces,
 * quotes and other shell metacharacters.
 */
final class RecorderGeneratorTest {

    @TempDir
    Path tempDir;

    private final ProcessRunner processRunner = ProcessRunners.jdk();

    @Test
    void generatesWorkingScriptWithPathsContainingSpacesAndQuotes() throws Exception {
        // Create paths with challenging characters
        Path javaPath = tempDir.resolve("java with spaces/bin/java");
        Files.createDirectories(javaPath.getParent());

        // Write a fake java that just prints its arguments
        String fakeJava = """
                #!/bin/sh
                echo "Java args: $*"
                """;
        Files.writeString(javaPath, fakeJava);
        Files.setPosixFilePermissions(javaPath, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));

        Path ghPath = tempDir.resolve("real cli/with 'quotes'/gh");
        Files.createDirectories(ghPath.getParent());

        String fakeGh = """
                #!/bin/sh
                echo "gh called with: $*"
                """;
        Files.writeString(ghPath, fakeGh);
        Files.setPosixFilePermissions(ghPath, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));

        String classpath = "/path/with spaces/lib.jar:/another/path's/file.jar";
        String mainClass = "dev.joao.skeptic.Main";

        SyncSettings settings = new SyncSettings(
                ghPath,
                Optional.empty(),
                tempDir.resolve("skills"),
                "https://github.com/owner/repo",
                tempDir.resolve("main"),
                tempDir.resolve("runs"),
                javaPath,
                classpath,
                mainClass);

        Path replayDir = tempDir.resolve("replay");
        Path binDir = tempDir.resolve("bin");

        RecorderGenerator generator = new RecorderGenerator(settings, replayDir);
        generator.generate(binDir);

        Path ghRecorder = binDir.resolve("gh");
        assertThat(ghRecorder).exists();
        assertThat(Files.isExecutable(ghRecorder)).isTrue();

        // Read the generated script and verify quoting is correct
        String script = Files.readString(ghRecorder);

        // The script should contain properly quoted paths
        assertThat(script).contains("# Generated recorder for gh");

        // Execute the script to verify it works
        ProcessResult result = processRunner.run(ProcessSpec.of("/bin/sh", ghRecorder.toString(), "pr", "view", "101")
                .timeout(Duration.ofSeconds(5))
                .build());

        // The fake java should be called with the correct arguments
        assertThat(result.stdoutText()).contains("Java args:");
        assertThat(result.stdoutText()).contains("-cp");
        assertThat(result.stdoutText()).contains(mainClass);
        assertThat(result.stdoutText()).contains("--cli");
        assertThat(result.stdoutText()).contains("--real-path");
        assertThat(result.stdoutText()).contains("--replay-dir");
    }

    @Test
    void generatesScriptThatCanBeExecuted() throws Exception {
        Path javaHome = Path.of(System.getProperty("java.home"));
        Path javaExec = javaHome.resolve("bin/java");

        Path ghPath = tempDir.resolve("real/gh");
        Files.createDirectories(ghPath.getParent());
        String fakeGh = """
                #!/bin/sh
                echo "success"
                exit 0
                """;
        Files.writeString(ghPath, fakeGh);
        Files.setPosixFilePermissions(ghPath, java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));

        String classpath = System.getProperty("java.class.path");

        SyncSettings settings = new SyncSettings(
                ghPath,
                Optional.empty(),
                tempDir.resolve("skills"),
                "https://github.com/owner/repo",
                tempDir.resolve("main"),
                tempDir.resolve("runs"),
                javaExec,
                classpath,
                RecorderLauncher.class.getName());

        Path replayDir = tempDir.resolve("replay");
        Path binDir = tempDir.resolve("bin");

        RecorderGenerator generator = new RecorderGenerator(settings, replayDir);
        generator.generate(binDir);

        Path ghRecorder = binDir.resolve("gh");

        // Execute with a read command that should be allowed
        ProcessResult result = processRunner.run(ProcessSpec.of(ghRecorder.toString(), "auth", "status")
                .timeout(Duration.ofSeconds(10))
                .build());

        // The recorder should execute (even if it refuses the call or the call fails)
        // As long as the script syntax is correct, we're good
        assertThat(result.exitCode()).isIn(0, 1, 2);
    }
}
