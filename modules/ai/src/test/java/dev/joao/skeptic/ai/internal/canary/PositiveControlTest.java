package dev.joao.skeptic.ai.internal.canary;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.canary.PreflightResult.Check;
import dev.joao.skeptic.ai.internal.runner.ShimInstaller;
import dev.joao.skeptic.cli.ProcessRunners;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The canary's positive control (wave 2b review, AI-4 A3). */
class PositiveControlTest {
    /** Only a probe that never connects waits this long, and then the check fails, which is what is asserted. */
    private static final Duration WAIT = Duration.ofSeconds(30);

    @TempDir
    Path temp;

    private Path script(String name, String body) throws Exception {
        Path file = temp.resolve(name);
        Files.writeString(file, body, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
        return file;
    }

    @Test
    void aProbeThatConnectsPasses() throws Exception {
        Path probe =
                script("probe", "#!/bin/bash\n( exec 3<>\"/dev/tcp/127.0.0.1/$SKEPTIC_CANARY_PORT\" ) 2>/dev/null\n");
        List<Check> checks = PositiveControl.run(
                ProcessRunners.jdk(),
                List.of(new PositiveControl.Probe("p", List.of(probe.toString()), temp)),
                temp,
                WAIT);
        assertThat(checks).singleElement().satisfies(c -> {
            assertThat(c.name()).isEqualTo("network-control-p");
            assertThat(c.passed()).isTrue();
        });
    }

    @Test
    void aProbeThatCannotConnectFails() throws Exception {
        // The probe line of a shell without /dev/tcp (dash, or a future /bin/sh): it never connects
        Path probe = script("probe", "#!/bin/sh\nexit 0\n");
        List<Check> checks = PositiveControl.run(
                ProcessRunners.jdk(),
                List.of(new PositiveControl.Probe("p", List.of(probe.toString()), temp)),
                temp,
                Duration.ofMillis(200));
        assertThat(checks).singleElement().satisfies(c -> {
            assertThat(c.passed()).isFalse();
            assertThat(c.detail()).contains("never connected");
        });
    }

    @Test
    void theInstalledCanaryScriptConnectsUnderItsOwnShebang() throws Exception {
        Path bin = temp.resolve("control/bin");
        ShimInstaller.installCanary(bin);
        Files.createDirectories(temp.resolve("work/tmp"));
        assertThat(Files.readAllLines(bin.resolve("canary")).getFirst()).isEqualTo("#!/bin/bash");

        List<Check> checks = PositiveControl.run(
                ProcessRunners.jdk(),
                List.of(new PositiveControl.Probe(
                        "canary", List.of(bin.resolve("canary").toString(), "n"), temp)),
                temp,
                WAIT);
        assertThat(checks).singleElement().satisfies(c -> assertThat(c.passed()).isTrue());
    }

    @Test
    void theSameScriptUnderDashNeverConnectsWhichIsWhyTheShebangMatters() throws Exception {
        Path bin = temp.resolve("control/bin");
        ShimInstaller.installCanary(bin);
        Files.createDirectories(temp.resolve("work/tmp"));
        List<Check> checks = PositiveControl.run(
                ProcessRunners.jdk(),
                List.of(new PositiveControl.Probe(
                        "dash", List.of("/bin/dash", bin.resolve("canary").toString(), "n"), temp)),
                temp,
                Duration.ofMillis(200));
        assertThat(checks).singleElement().satisfies(c -> assertThat(c.passed()).isFalse());
    }
}
