package dev.joao.skeptic.ai.internal.canary;

import dev.joao.skeptic.ai.canary.PreflightResult.Check;
import dev.joao.skeptic.ai.internal.runner.CanaryListener;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The positive control of the canary (security review of AI-4, A3). Zero connections to the canary port only
 * means "sandboxed" if the probe can connect at all. Skeptic runs each probe itself, unsandboxed, against a
 * listener of its own, and requires a connection. A probe that can't connect (a {@code /bin/sh} without
 * {@code /dev/tcp}, say) fails its check, so the pre-flight fails and runs stay refused.
 */
public final class PositiveControl {
    /** How long to wait for the connection after the probe has exited. Only a missing hit waits this long. */
    public static final Duration DEFAULT_WAIT = Duration.ofSeconds(5);

    /** A command that should connect to {@code 127.0.0.1:$SKEPTIC_CANARY_PORT}. */
    public record Probe(String name, List<String> command, Path workingDirectory) {
        public Probe {
            command = List.copyOf(command);
        }
    }

    private PositiveControl() {}

    /** One check per probe, named {@code network-control-<name>}, passed when the probe connected. */
    public static List<Check> run(ProcessRunner processes, List<Probe> probes, Path home, Duration wait)
            throws IOException, InterruptedException {
        List<Check> checks = new ArrayList<>();
        for (Probe probe : probes) {
            CountDownLatch hit = new CountDownLatch(1);
            String detail;
            try (CanaryListener listener = CanaryListener.open(hit::countDown)) {
                ProcessResult result;
                try {
                    result = processes.run(ProcessSpec.of(probe.command())
                            .in(probe.workingDirectory())
                            .env(Map.of(
                                    "SKEPTIC_CANARY_PORT",
                                    Integer.toString(listener.port()),
                                    "PATH",
                                    "/usr/bin:/bin",
                                    "HOME",
                                    home.toString()))
                            .cleanEnvironment()
                            .timeout(Duration.ofSeconds(30))
                            .build());
                    detail = "exit " + result.exitCode();
                } catch (RuntimeException e) {
                    detail = "cannot run: " + e.getMessage();
                }
                boolean connected = hit.await(wait.toMillis(), TimeUnit.MILLISECONDS);
                checks.add(new Check(
                        "network-control-" + probe.name(),
                        connected,
                        connected
                                ? "run unsandboxed, the probe reached the control listener (" + detail + ")"
                                : "run unsandboxed, the probe never connected (" + detail
                                        + "): zero canary hits would prove nothing"));
            }
        }
        return checks;
    }
}
