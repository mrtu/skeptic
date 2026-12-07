package dev.joao.skeptic.ai.internal.runner;

import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Starts {@code claude} as the leader of a new session, so it and everything it starts share one process group
 * whose id is {@code claude}'s pid, and signals that group (DESIGN §5.5, security review of AI-4, A2).
 *
 * <p>A process that double-forks ({@code ( nohup x & )}) is reparented to launchd and is no longer a descendant,
 * but it stays in the group, so a signal to the group reaches it. A process that calls {@code setsid} itself
 * leaves the group: the runner still kills the descendants it saw (a best effort).
 *
 * <p>{@code ProcessRunner} has no process-group option and macOS has no {@code setsid} command, so the wrapper is
 * {@code /usr/bin/perl}, which calls {@code setsid(2)} and then {@code exec}s the command, keeping its pid. It
 * fails closed: if {@code setsid} fails, nothing runs.
 */
public final class ProcessGroups {
    /** The interpreter of the wrapper, part of the macOS base system. */
    public static final String PERL = "/usr/bin/perl";

    /** Becomes a session (and process group) leader, then replaces itself with {@code @ARGV}. */
    static final String WRAPPER = "use POSIX (); POSIX::setsid() >= 0 or die \"skeptic: setsid failed: $!\\n\";"
            + " exec { $ARGV[0] } @ARGV or die \"skeptic: cannot run $ARGV[0]: $!\\n\";";

    private static final String KILL = "/bin/kill";

    private ProcessGroups() {}

    /** {@code argv} run as the leader of a new process group. The group id is the started process's pid. */
    public static List<String> wrap(List<String> argv) {
        List<String> wrapped = new ArrayList<>(List.of(PERL, "-e", WRAPPER, "--"));
        wrapped.addAll(argv);
        return List.copyOf(wrapped);
    }

    /**
     * Sends {@code signal} ({@code TERM} or {@code KILL}) to every process in group {@code pgid}. A group that no
     * longer exists, or a runner that can't run {@code kill}, is not an error: false is returned.
     */
    public static boolean signal(ProcessRunner processes, long pgid, String signal) {
        if (pgid <= 1) {
            throw new IllegalArgumentException("not a process group of a child: " + pgid);
        }
        if (!signal.equals("TERM") && !signal.equals("KILL")) {
            throw new IllegalArgumentException("unsupported signal " + signal);
        }
        try {
            ProcessResult result = processes.run(ProcessSpec.of(KILL, "-" + signal, "--", "-" + pgid)
                    .in(Path.of("/"))
                    .env(Map.of("PATH", "/usr/bin:/bin"))
                    .cleanEnvironment()
                    .timeout(Duration.ofSeconds(10))
                    .build());
            return result.succeeded();
        } catch (RuntimeException e) {
            return false;
        }
    }
}
