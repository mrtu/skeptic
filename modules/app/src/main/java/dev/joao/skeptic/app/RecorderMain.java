package dev.joao.skeptic.app;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.workflows.sync.RecorderLauncher;
import java.time.Clock;

/**
 * Entry point of the {@code gh} and {@code linear} recorder wrappers that sync generates (WF-1). Runs without
 * Spring: it is started once per recorded CLI call.
 */
public final class RecorderMain {
    private RecorderMain() {}

    public static void main(String[] args) {
        System.exit(
                RecorderLauncher.run(args, Clock.systemUTC(), ProcessRunners.jdk(), System.in, System.out, System.err));
    }
}
