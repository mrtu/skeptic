package dev.joao.skeptic.workflows.sync;

import dev.joao.skeptic.cli.ProcessRunners;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

/** Test stand-in for the app's recorder main, with a fixed clock. */
public final class TestRecorderMain {
    private TestRecorderMain() {}

    public static void main(String[] args) {
        Clock clock = Clock.fixed(Instant.parse("2026-12-04T10:00:00Z"), ZoneOffset.UTC);
        System.exit(RecorderLauncher.run(args, clock, ProcessRunners.jdk(), System.in, System.out, System.err));
    }
}
