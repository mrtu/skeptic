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
 * leaves the group: {@link Leftovers} finds those (wave 3 review F4-1).
 *
 * <p>{@code ProcessRunner} has no process-group option and macOS has no {@code setsid} command, so the wrapper is
 * {@code /usr/bin/perl}. It fails closed: if {@code setsid} or the watchdog fails, nothing runs. In order it
 *
 * <ol>
 *   <li>calls {@code setsid(2)}, so its pid becomes the group id,
 *   <li>refuses a command that is not an executable file, with {@link #CANNOT_RUN_EXIT} and a line starting
 *       {@link #CANNOT_RUN_PREFIX} on stderr (F4-6),
 *   <li>double-forks a watchdog into the group that reads its stdin, a pipe whose write end only the JVM holds, and
 *       SIGKILLs the group at end of file. The JVM keeps that pipe open for the whole run ({@code openStdin}), so the
 *       group dies with the JVM, even on SIGKILL or a crash where no {@code close()} runs (F4-2),
 *   <li>points its own stdin at {@code /dev/null}, so {@code claude} never reads the pipe, and {@code exec}s the
 *       command, keeping its pid.
 * </ol>
 */
public final class ProcessGroups {
    /** The interpreter of the wrapper, part of the macOS base system. */
    public static final String PERL = "/usr/bin/perl";

    /** The wrapper's exit status when the command can't be executed. */
    public static final int CANNOT_RUN_EXIT = 127;

    /** The start of the wrapper's stderr line when the command can't be executed. */
    public static final String CANNOT_RUN_PREFIX = "skeptic: cannot run ";

    /** See the class comment for the steps. */
    static final String WRAPPER = "use strict; use POSIX ();"
            + " POSIX::setsid() >= 0 or die \"skeptic: setsid failed: $!\\n\";"
            + " my $group = $$;"
            + " if (!(-f $ARGV[0] && -x _)) {"
            + "   print STDERR \"" + CANNOT_RUN_PREFIX + "$ARGV[0]: not an executable file\\n\";"
            + "   POSIX::_exit(" + CANNOT_RUN_EXIT + "); }"
            + " my $first = fork; defined $first or die \"skeptic: fork failed: $!\\n\";"
            + " if ($first == 0) {"
            + "   my $second = fork; defined $second or POSIX::_exit(1); POSIX::_exit(0) if $second;"
            + "   chdir '/'; open(STDOUT, '>', '/dev/null'); open(STDERR, '>', '/dev/null');"
            + "   while (1) { my $n = sysread(STDIN, my $buffer, 512); next if !defined $n && $!{EINTR}; last if !$n; }"
            + "   kill 'KILL', -$group; POSIX::_exit(0); }"
            + " waitpid($first, 0); $? == 0 or die \"skeptic: cannot start the watchdog\\n\";"
            + " open(STDIN, '<', '/dev/null') or die \"skeptic: cannot reopen stdin: $!\\n\";"
            + " exec { $ARGV[0] } @ARGV;"
            + " print STDERR \"" + CANNOT_RUN_PREFIX + "$ARGV[0]: $!\\n\"; POSIX::_exit(" + CANNOT_RUN_EXIT + ");";

    private static final String KILL = "/bin/kill";

    private ProcessGroups() {}

    /**
     * {@code argv} run as the leader of a new process group. The group id is the started process's pid. The spec must
     * keep stdin open ({@code openStdin}) for as long as the run should live: closing it kills the group.
     */
    public static List<String> wrap(List<String> argv) {
        List<String> wrapped = new ArrayList<>(List.of(PERL, "-e", WRAPPER, "--"));
        wrapped.addAll(argv);
        return List.copyOf(wrapped);
    }

    /** Whether an exit status and stderr are the wrapper's report that the command could not be executed. */
    public static boolean cannotRun(int exit, String stderr) {
        return exit == CANNOT_RUN_EXIT && stderr.strip().startsWith(CANNOT_RUN_PREFIX);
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
