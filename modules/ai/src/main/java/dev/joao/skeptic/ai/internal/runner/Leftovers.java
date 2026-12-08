package dev.joao.skeptic.ai.internal.runner;

import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Finds and kills every process a run leaves behind (DESIGN §5.5, wave 3 review F4-1).
 *
 * <p>Three nets, each for a way out of {@code claude}'s process group:
 *
 * <ol>
 *   <li>The group of every descendant seen while {@code claude} runs ({@link #observe}). A process that calls
 *       {@code setsid} leads a new group, and whatever it double-forks stays in that group after it exits. A group id
 *       whose pid now belongs to a different process was reused, and is skipped.
 *   <li>Every descendant seen that is still alive.
 *   <li>After {@code claude} has exited, a sweep for any process whose working directory ({@code lsof}) is the run's
 *       {@code repo/} or {@code work/}, or below them, and for any process launchd adopted (a double fork's escapee)
 *       whose arguments ({@code ps}) name the run root. {@code claude} and everything it starts work in {@code repo/},
 *       and the sandbox lets them write only in {@code work/}, so a process that left the group without also leaving
 *       those is found. The JVM, its ancestors and its other children are never touched, nor is a process with an
 *       ancestor older than the run (the user's terminal in {@code repo/}, say). Rounds repeat until one finds
 *       nothing, so a child forked during the sweep is found in the next round.
 * </ol>
 *
 * <p>A process with a living parent that only names the run root in its arguments, or that works in the run root
 * itself, is not killed: the user's {@code tail -f} of a run log, from a terminal opened during the run, looks just
 * like that (wave 4 review, F8-1). An app the user opens on the run root during the run, which launchd starts, is
 * the case left. The environment is not used either: macOS hides it for Apple's and hardened binaries ({@code ps -E} shows
 * nothing for {@code /bin/sleep}), so it would only look like a net.
 *
 * <p>Residual: a process that leaves the group, moves out of {@code repo/} and {@code work/}, keeps a living parent
 * outside them, and whose new group was never sampled while its leader was a descendant (all within one 500 ms sample), is not found. It still runs
 * inside the sandbox.
 */
public final class Leftovers {
    static final String PS = "/bin/ps";
    static final String LSOF = "/usr/sbin/lsof";
    private static final int MAX_SWEEP_ROUNDS = 20;

    private final ProcessRunner processes;
    /** {@code repo/} and {@code work/} under each form of the run root: where the run's processes work. */
    private final List<String> workspaceForms;

    private final List<String> runRootForms;

    private final long self = ProcessHandle.current().pid();
    private final Map<Long, ProcessHandle> seen = new ConcurrentHashMap<>();
    /** Group id to its leader when the group was first seen, empty when the leader had already gone. */
    private final Map<Long, Optional<ProcessHandle>> groups = new ConcurrentHashMap<>();

    private final AtomicBoolean swept = new AtomicBoolean();
    /** When the run root was made: the start of the run until {@code claude}'s own start is known. */
    private final Optional<Instant> runRootCreated;

    private volatile Optional<Instant> claudeStarted = Optional.empty();

    public Leftovers(ProcessRunner processes, Path runRoot) {
        this.processes = processes;
        Set<String> forms = new LinkedHashSet<>();
        forms.add(runRoot.toAbsolutePath().normalize().toString());
        Optional<Instant> created = Optional.empty();
        try {
            forms.add(runRoot.toRealPath().toString());
            created = Optional.of(Files.readAttributes(runRoot, BasicFileAttributes.class)
                    .creationTime()
                    .toInstant());
        } catch (IOException e) {
            // A run root that does not exist yet has no processes in it
        }
        this.runRootForms = List.copyOf(forms);
        this.workspaceForms = forms.stream()
                .flatMap(root -> java.util.stream.Stream.of(root + "/repo", root + "/work"))
                .toList();
        this.runRootCreated = created;
    }

    /**
     * Records the descendants of {@code claudePid} and the process group of each. Every sample asks again, since a
     * descendant seen before may call {@code setsid} later.
     */
    public void observe(long claudePid) {
        List<ProcessHandle> current = new ArrayList<>();
        Optional<ProcessHandle> claudeHandle = ProcessHandle.of(claudePid);
        if (claudeStarted.isEmpty()) {
            claudeStarted = claudeHandle.flatMap(h -> h.info().startInstant());
        }
        claudeHandle.ifPresent(claude -> claude.descendants().forEach(handle -> {
            seen.put(handle.pid(), handle);
            current.add(handle);
        }));
        if (current.isEmpty()) {
            return;
        }
        String pids =
                current.stream().map(h -> Long.toString(h.pid())).collect(Collectors.joining(",", self + ",", ""));
        Map<Long, Long> pgids = parsePairs(ps("-o", "pid=,pgid=", "-p", pids));
        Long ownGroup = pgids.get(self);
        for (ProcessHandle handle : current) {
            Long pgid = pgids.get(handle.pid());
            if (pgid != null && pgid > 1 && pgid != claudePid && !pgid.equals(ownGroup)) {
                groups.computeIfAbsent(pgid, ProcessHandle::of);
            }
        }
    }

    /** The groups recorded so far, for tests. */
    Set<Long> groups() {
        return Set.copyOf(groups.keySet());
    }

    /** Records a group as {@link #observe} does, for tests. */
    void recordGroup(long pgid, Optional<ProcessHandle> leader) {
        groups.put(pgid, leader);
    }

    /**
     * SIGKILL to {@code claude}'s group, to every recorded group that was not reused, to every descendant seen that
     * is alive, and, once per run, the sweep of the run root.
     */
    public void kill(long claudePid) {
        ProcessGroups.signal(processes, claudePid, "KILL");
        groups.forEach((pgid, leader) -> {
            Optional<ProcessHandle> now = ProcessHandle.of(pgid);
            boolean reused = now.isPresent() && !now.equals(leader);
            if (!reused) {
                ProcessGroups.signal(processes, pgid, "KILL");
            }
        });
        for (ProcessHandle handle : seen.values()) {
            if (handle.isAlive()) {
                handle.destroyForcibly();
            }
        }
        if (swept.compareAndSet(false, true)) {
            sweep();
        }
    }

    /** Kills processes under the run root until a round finds none. Returns the pids killed. */
    public Set<Long> sweep() {
        Set<Long> killed = new HashSet<>();
        for (int round = 0; round < MAX_SWEEP_ROUNDS; round++) {
            Set<Long> found = underRunRoot();
            if (found.isEmpty()) {
                break;
            }
            for (long pid : found) {
                ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
            }
            killed.addAll(found);
        }
        return killed;
    }

    /**
     * Pids of processes, other than the JVM's own family, that work in the run's {@code repo/} or {@code work/}, or
     * that launchd adopted and whose arguments name the run root.
     */
    Set<Long> underRunRoot() {
        Map<Long, Long> parents = new HashMap<>();
        Map<Long, String> lines = new HashMap<>();
        for (String line : ps("-A", "-ww", "-o", "pid=,ppid=,command=").lines().toList()) {
            String[] parts = line.strip().split("\\s+", 3);
            if (parts.length < 2) {
                continue;
            }
            try {
                long pid = Long.parseLong(parts[0]);
                parents.put(pid, Long.parseLong(parts[1]));
                lines.put(pid, parts.length == 3 ? parts[2] : "");
            } catch (NumberFormatException e) {
                // Not a process line
            }
        }
        Map<Long, String> cwds = workingDirectories();
        Optional<Instant> runStart = claudeStarted.or(() -> runRootCreated);
        Set<Long> found = new HashSet<>();
        Set<Long> candidates = new HashSet<>(lines.keySet());
        candidates.addAll(cwds.keySet());
        for (long pid : candidates) {
            if (pid <= 1 || protectedPid(pid, parents)) {
                continue;
            }
            String cwd = cwds.get(pid);
            String line = lines.get(pid);
            boolean working = cwd != null && isInWorkspace(cwd);
            // A double fork leaves the escapee to launchd. A command the user runs has a shell for a parent
            boolean orphanNamingIt = line != null && Long.valueOf(1).equals(parents.get(pid)) && mentionsRunRoot(line);
            if ((working || orphanNamingIt) && startedWithTheRun(pid, parents, runStart)) {
                found.add(pid);
            }
        }
        return found;
    }

    /**
     * Whether {@code pid} and each of its ancestors below launchd started at or after the run did. The run's leftovers
     * do, being forked from it. The user's terminal, or an editor opened before the run, does not, so a shell the user
     * moved into the run root is spared. Unknown start times spare the process.
     */
    private static boolean startedWithTheRun(long pid, Map<Long, Long> parents, Optional<Instant> runStart) {
        if (runStart.isEmpty()) {
            return true;
        }
        Set<Long> visited = new HashSet<>();
        long current = pid;
        while (current > 1 && visited.add(current)) {
            Optional<Instant> started =
                    ProcessHandle.of(current).flatMap(h -> h.info().startInstant());
            if (started.isEmpty() || started.get().isBefore(runStart.get())) {
                return false;
            }
            Long parent = parents.get(current);
            if (parent == null) {
                break;
            }
            current = parent;
        }
        return true;
    }

    /** The JVM, its ancestors and its descendants: a child of the JVM may work in the run root after the run. */
    private boolean protectedPid(long pid, Map<Long, Long> parents) {
        if (pid == self) {
            return true;
        }
        Set<Long> visited = new HashSet<>();
        long current = pid;
        while (current > 1 && visited.add(current)) {
            if (current == self) {
                return true;
            }
            Long parent = parents.get(current);
            if (parent == null) {
                break;
            }
            current = parent;
        }
        // An ancestor of the JVM
        long ancestor = self;
        visited.clear();
        while (ancestor > 1 && visited.add(ancestor)) {
            Long parent = parents.get(ancestor);
            if (parent == null) {
                break;
            }
            if (parent == pid) {
                return true;
            }
            ancestor = parent;
        }
        return false;
    }

    /** Whether {@code text} holds a run root form not followed by another name character. */
    boolean mentionsRunRoot(String text) {
        for (String root : runRootForms) {
            int from = 0;
            while (true) {
                int at = text.indexOf(root, from);
                if (at < 0) {
                    break;
                }
                int end = at + root.length();
                if (end == text.length() || !isNameCharacter(text.charAt(end))) {
                    return true;
                }
                from = at + 1;
            }
        }
        return false;
    }

    private static boolean isNameCharacter(char c) {
        return Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '-';
    }

    /** Whether {@code path} is the run's {@code repo/} or {@code work/}, or below one of them. */
    boolean isInWorkspace(String path) {
        for (String dir : workspaceForms) {
            if (path.equals(dir) || path.startsWith(dir + "/")) {
                return true;
            }
        }
        return false;
    }

    /** Pid to working directory, from {@code lsof -Fpn}: a {@code p} line then its {@code n} line. */
    private Map<Long, String> workingDirectories() {
        List<String> command = new ArrayList<>(List.of(LSOF, "-n", "-P", "-w", "-a", "-d", "cwd"));
        ProcessHandle.current().info().user().ifPresent(user -> command.addAll(List.of("-u", user)));
        command.add("-Fpn");
        Map<Long, String> cwds = new HashMap<>();
        long pid = -1;
        for (String line : run(command).lines().toList()) {
            if (line.startsWith("p")) {
                try {
                    pid = Long.parseLong(line.substring(1));
                } catch (NumberFormatException e) {
                    pid = -1;
                }
            } else if (line.startsWith("n") && pid > 0) {
                cwds.put(pid, line.substring(1));
            }
        }
        return cwds;
    }

    private static Map<Long, Long> parsePairs(String text) {
        Map<Long, Long> pairs = new HashMap<>();
        for (String line : text.lines().toList()) {
            String[] parts = line.strip().split("\\s+", 3);
            if (parts.length == 2) {
                try {
                    pairs.put(Long.parseLong(parts[0]), Long.parseLong(parts[1]));
                } catch (NumberFormatException e) {
                    // Not a process line
                }
            }
        }
        return pairs;
    }

    private String ps(String... args) {
        List<String> command = new ArrayList<>(List.of(PS));
        command.addAll(List.of(args));
        return run(command);
    }

    /** Stdout of a listing command, or empty when it can't run. Exit 1 of {@code lsof} only means nothing found. */
    private String run(List<String> command) {
        try {
            ProcessResult result = processes.run(ProcessSpec.of(command)
                    .in(Path.of("/"))
                    .env(Map.of("PATH", "/usr/bin:/bin:/usr/sbin:/sbin"))
                    .cleanEnvironment()
                    .timeout(Duration.ofSeconds(30))
                    .build());
            return result.stdoutText();
        } catch (RuntimeException e) {
            return "";
        }
    }
}
