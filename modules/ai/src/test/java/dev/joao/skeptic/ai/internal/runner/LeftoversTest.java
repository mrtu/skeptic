package dev.joao.skeptic.ai.internal.runner;

import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** What {@link Leftovers} kills, and what it must never touch (wave 3 review F4-1). */
class LeftoversTest {
    private static final long HANG_GUARD_SECONDS = 120;

    @TempDir
    Path temp;

    private final ProcessRunner jdk = ProcessRunners.jdk();
    private final List<Long> started = new ArrayList<>();

    @AfterEach
    void killStarted() {
        started.forEach(pid -> ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly));
    }

    private RunningProcess start(Path in, String... command) {
        RunningProcess process = jdk.start(ProcessSpec.of(command)
                .in(in)
                .env(Map.of("PATH", "/usr/bin:/bin"))
                .cleanEnvironment()
                .timeout(Duration.ofMinutes(5))
                .build());
        started.add(process.pid());
        return process;
    }

    private static long awaitPid(Path file) throws InterruptedException, java.io.IOException {
        long guard = System.nanoTime() + TimeUnit.SECONDS.toNanos(HANG_GUARD_SECONDS);
        while (!Files.exists(file) || Files.readString(file).isBlank()) {
            assertThat(System.nanoTime() - guard).as("hang guard").isNegative();
            Thread.sleep(20);
        }
        return Long.parseLong(Files.readString(file).strip());
    }

    private static void awaitExit(long pid) throws Exception {
        Optional<ProcessHandle> handle = ProcessHandle.of(pid);
        if (handle.isPresent()) {
            handle.get().onExit().get(HANG_GUARD_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void theSweepKillsAnOrphanInTheRunRootButNeverAChildOfTheJvm() throws Exception {
        Path runRoot = Files.createDirectories(temp.resolve("runs/01RUN"));
        Path repo = Files.createDirectories(runRoot.resolve("repo"));
        // A child of the JVM working in the run root, as the app's git processes may after the run
        RunningProcess child = start(repo, "/bin/sleep", "300");
        // An orphan reparented to launchd, working in the run root
        Path orphanPid = temp.resolve("orphan.pid");
        start(
                repo,
                "/usr/bin/perl",
                "-e",
                "use POSIX (); my $c = fork; if ($c) { open(my $f, '>', $ARGV[0]); print $f \"$c\\n\"; close $f; exit 0 }"
                        + " open(STDOUT, '>', '/dev/null'); open(STDERR, '>', '/dev/null'); exec '/bin/sleep', '300';",
                orphanPid.toString());
        long orphan = awaitPid(orphanPid);
        started.add(orphan);
        // Another run whose root starts with the same characters is not this run
        Path other = Files.createDirectories(temp.resolve("runs/01RUNX/repo"));
        Path otherPid = temp.resolve("other.pid");
        start(
                other,
                "/usr/bin/perl",
                "-e",
                "my $c = fork; if ($c) { open(my $f, '>', $ARGV[0]); print $f \"$c\\n\"; close $f; exit 0 }"
                        + " open(STDOUT, '>', '/dev/null'); open(STDERR, '>', '/dev/null'); exec '/bin/sleep', '300';",
                otherPid.toString());
        long otherOrphan = awaitPid(otherPid);
        started.add(otherOrphan);

        java.util.Set<Long> killed = new Leftovers(jdk, runRoot).sweep();

        assertThat(killed)
                .contains(orphan)
                .doesNotContain(
                        child.pid(), otherOrphan, ProcessHandle.current().pid());
        awaitExit(orphan);
        assertThat(child.isAlive()).isTrue();
        assertThat(ProcessHandle.of(otherOrphan).map(ProcessHandle::isAlive)).contains(true);
    }

    @Test
    void aShellOlderThanTheRunIsSparedWhenItsChildWorksInTheRunRoot() throws Exception {
        // The user's terminal, played by an orphan started before claude. During the run the orphan starts a child
        // that works in the run root, as `cd ~/.skeptic/runs/<id>/repo && less x` would
        Path go = temp.resolve("go");
        Path childPid = temp.resolve("child.pid");
        Path runRoot = Files.createDirectories(temp.resolve("runs/01RUN/repo")).getParent();
        start(
                temp,
                "/usr/bin/perl",
                "-e",
                "my $c = fork; exit 0 if $c; open(STDOUT, '>', '/dev/null'); open(STDERR, '>', '/dev/null');"
                        + " until (-e $ARGV[0]) { select(undef, undef, undef, 0.02) }"
                        + " my $k = fork; if ($k == 0) { chdir $ARGV[1] or die; exec '/bin/sleep', '300' }"
                        + " open(my $f, '>', $ARGV[2]); print $f \"$k\\n\"; close $f; sleep 300;",
                go.toString(),
                runRoot.resolve("repo").toString(),
                childPid.toString());
        // The orphan must be older than claude: wait until it exists, then start claude
        long guard = System.nanoTime() + TimeUnit.SECONDS.toNanos(HANG_GUARD_SECONDS);
        Optional<ProcessHandle> shell = Optional.empty();
        while (shell.isEmpty()) {
            assertThat(System.nanoTime() - guard).as("hang guard").isNegative();
            shell = ProcessHandle.allProcesses()
                    .filter(h -> h.parent().map(ProcessHandle::pid).orElse(0L) == 1L)
                    .filter(h -> h.info()
                            .arguments()
                            .map(a -> String.join(" ", a).contains(go.toString()))
                            .orElse(false))
                    .findFirst();
            Thread.sleep(20);
        }
        started.add(shell.get().pid());
        RunningProcess claude = start(runRoot.resolve("repo"), "/bin/sleep", "300");
        assertThat(ProcessHandle.of(claude.pid())
                        .orElseThrow()
                        .info()
                        .startInstant()
                        .orElseThrow())
                .as("claude is younger than the shell")
                .isAfter(shell.get().info().startInstant().orElseThrow());
        Leftovers leftovers = new Leftovers(jdk, runRoot);
        leftovers.observe(claude.pid());
        Files.writeString(go, "go");
        long child = awaitPid(childPid);
        started.add(child);

        java.util.Set<Long> killed = leftovers.sweep();

        assertThat(killed).doesNotContain(child, shell.get().pid());
        assertThat(ProcessHandle.of(child).map(ProcessHandle::isAlive)).contains(true);
    }

    @Test
    void aTerminalOpenedDuringTheRunThatTailsARunLogIsSpared() throws Exception {
        // F8-1: the user opens a terminal during the run and tails a log in the run root. Every ancestor below
        // launchd is younger than claude, and the command names the run root, but it works outside the run
        Path runRoot = Files.createDirectories(temp.resolve("runs/01RUN"));
        Path repo = Files.createDirectories(runRoot.resolve("repo"));
        Path log = Files.createDirectories(runRoot.resolve("work/tmp")).resolve("claude-stderr.log");
        Files.writeString(log, "x\n");
        RunningProcess claude = start(repo, "/bin/sleep", "300");
        Leftovers leftovers = new Leftovers(jdk, runRoot);
        leftovers.observe(claude.pid());
        Path tailPid = temp.resolve("tail.pid");
        // The terminal, an orphan here, reads the log's path from a file: its own arguments don't name the run
        Path target = temp.resolve("target");
        Files.writeString(target, log.toString());
        start(
                temp,
                "/usr/bin/perl",
                "-e",
                "my $c = fork; exit 0 if $c; open(STDOUT, '>', '/dev/null'); open(STDERR, '>', '/dev/null');"
                        + " open(my $t, '<', $ARGV[0]); my $log = <$t>; close $t;"
                        + " my $k = fork; if ($k == 0) { exec '/usr/bin/tail', '-f', $log }"
                        + " open(my $f, '>', $ARGV[1]); print $f \"$k\\n\"; close $f; sleep 300;",
                target.toString(),
                tailPid.toString());
        long tail = awaitPid(tailPid);
        started.add(tail);
        ProcessHandle.of(tail).flatMap(ProcessHandle::parent).ifPresent(p -> started.add(p.pid()));

        java.util.Set<Long> killed = leftovers.sweep();

        assertThat(killed).doesNotContain(tail);
        assertThat(ProcessHandle.of(tail).map(ProcessHandle::isAlive)).contains(true);
    }

    @Test
    void anOrphanInTheWorkDirectoryIsKilledButOneInTheRunRootItselfIsNot() throws Exception {
        Path runRoot = Files.createDirectories(temp.resolve("runs/01RUN"));
        Path work = Files.createDirectories(runRoot.resolve("work"));
        long inWork = orphanIn(work, "work.pid");
        long inRoot = orphanIn(runRoot, "root.pid");

        java.util.Set<Long> killed = new Leftovers(jdk, runRoot).sweep();

        assertThat(killed).contains(inWork).doesNotContain(inRoot);
        awaitExit(inWork);
        assertThat(ProcessHandle.of(inRoot).map(ProcessHandle::isAlive)).contains(true);
    }

    @Test
    void theSweepOfAnInterruptedRunKillsWhatItLeftInItsRoot() throws Exception {
        // F8-2: after the JVM died, the run's escapee works on in repo/. The start-up sweep finds it with the run
        // root's creation as the run's start
        Path runRoot = Files.createDirectories(temp.resolve("runs/01RUN"));
        long escapee = orphanIn(Files.createDirectories(runRoot.resolve("repo")), "escapee.pid");

        int killed = dev.joao.skeptic.ai.runner.RunLeftovers.sweep(jdk, runRoot);

        assertThat(killed).isEqualTo(1);
        awaitExit(escapee);
        assertThat(dev.joao.skeptic.ai.runner.RunLeftovers.sweep(jdk, temp.resolve("runs/none")))
                .isZero();
    }

    /** A sleep reparented to launchd, working in {@code dir}. */
    private long orphanIn(Path dir, String pidFile) throws Exception {
        Path file = temp.resolve(pidFile);
        start(
                dir,
                "/usr/bin/perl",
                "-e",
                "my $c = fork; if ($c) { open(my $f, '>', $ARGV[0]); print $f \"$c\\n\"; close $f; exit 0 }"
                        + " open(STDOUT, '>', '/dev/null'); open(STDERR, '>', '/dev/null'); exec '/bin/sleep', '300';",
                file.toString());
        long pid = awaitPid(file);
        started.add(pid);
        return pid;
    }

    @Test
    void theRunRootIsMatchedOnlyAsAWholeName() {
        Leftovers leftovers = new Leftovers(jdk, Path.of("/u/.skeptic/runs/01RUN"));

        assertThat(leftovers.isInWorkspace("/u/.skeptic/runs/01RUN/repo")).isTrue();
        assertThat(leftovers.isInWorkspace("/u/.skeptic/runs/01RUN/repo/src")).isTrue();
        assertThat(leftovers.isInWorkspace("/u/.skeptic/runs/01RUN/work/tmp")).isTrue();
        assertThat(leftovers.isInWorkspace("/u/.skeptic/runs/01RUN")).isFalse();
        assertThat(leftovers.isInWorkspace("/u/.skeptic/runs/01RUN/control")).isFalse();
        assertThat(leftovers.isInWorkspace("/u/.skeptic/runs/01RUN/repository")).isFalse();
        assertThat(leftovers.isInWorkspace("/u/.skeptic/runs/01RUNX/repo")).isFalse();
        assertThat(leftovers.isInWorkspace("/u/.skeptic/runs")).isFalse();

        assertThat(leftovers.mentionsRunRoot("/usr/bin/tail -f /u/.skeptic/runs/01RUN/work/tmp/x"))
                .isTrue();
        assertThat(leftovers.mentionsRunRoot("node x --dir=/u/.skeptic/runs/01RUN"))
                .isTrue();
        assertThat(leftovers.mentionsRunRoot("/u/.skeptic/runs/01RUNX/work /u/.skeptic/runs/01RUN-2"))
                .isFalse();
        assertThat(leftovers.mentionsRunRoot("/bin/sleep 300")).isFalse();
    }

    @Test
    void aRecordedGroupWhoseIdNowBelongsToAnotherProcessIsNotSignalled() throws Exception {
        ScriptedProcessRunner scripted = new ScriptedProcessRunner()
                .on(cmd("/bin/kill"), ProcessResult.ok(""))
                .on(cmd(Leftovers.PS), ProcessResult.ok(""))
                .on(cmd(Leftovers.LSOF), ProcessResult.ok(""));
        Leftovers leftovers = new Leftovers(scripted, temp);
        // A live process whose pid is the id of a group recorded while its leader was already gone: a reused pid
        long reused = start(temp, "/bin/sleep", "300").pid();
        leftovers.recordGroup(reused, Optional.empty());
        // A live leader that is the one recorded: the same group
        long same = start(temp, "/bin/sleep", "300").pid();
        leftovers.recordGroup(same, ProcessHandle.of(same));
        // A group whose leader has exited: its members still carry its id, which no new process can take
        RunningProcess gone = start(temp, "/usr/bin/true");
        gone.waitFor();
        awaitExit(gone.pid());
        leftovers.recordGroup(gone.pid(), Optional.empty());

        leftovers.kill(4242);

        List<List<String>> kills = scripted.calls().stream()
                .map(ProcessSpec::command)
                .filter(c -> c.getFirst().equals("/bin/kill"))
                .toList();
        assertThat(kills)
                .contains(
                        List.of("/bin/kill", "-KILL", "--", "-4242"),
                        List.of("/bin/kill", "-KILL", "--", "-" + same),
                        List.of("/bin/kill", "-KILL", "--", "-" + gone.pid()))
                .doesNotContain(List.of("/bin/kill", "-KILL", "--", "-" + reused));
    }

    @Test
    void observeRecordsTheGroupOfADescendantThatCalledSetsidAfterItWasFirstSeen() throws Exception {
        Path ready = temp.resolve("ready");
        Path go = temp.resolve("go");
        // claude, played by a shell whose child is first seen in claude's group and then calls setsid
        String child = "use POSIX (); until (-e $ARGV[0]) { select(undef, undef, undef, 0.02) }"
                + " POSIX::setsid() >= 0 or die; open(my $f, '>', $ARGV[1]); print $f \"$$\\n\"; close $f; sleep 300;";
        RunningProcess claude = start(
                temp,
                "/bin/sh",
                "-c",
                "/usr/bin/perl -e \"$0\" \"$1\" \"$2\"; wait",
                child,
                go.toString(),
                ready.toString());
        Leftovers leftovers = new Leftovers(jdk, temp.resolve("run"));
        long guard = System.nanoTime() + TimeUnit.SECONDS.toNanos(HANG_GUARD_SECONDS);
        while (ProcessHandle.of(claude.pid())
                .orElseThrow()
                .descendants()
                .findAny()
                .isEmpty()) {
            assertThat(System.nanoTime() - guard).as("hang guard").isNegative();
            Thread.sleep(20);
        }
        leftovers.observe(claude.pid());
        assertThat(leftovers.groups()).as("still in claude's group").isEmpty();

        Files.writeString(go, "go");
        long setsid = awaitPid(ready);
        started.add(setsid);
        leftovers.observe(claude.pid());

        assertThat(leftovers.groups()).containsExactly(setsid);
    }
}
