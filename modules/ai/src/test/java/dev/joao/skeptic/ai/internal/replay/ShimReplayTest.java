package dev.joao.skeptic.ai.internal.replay;

import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.replay.Recorder;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Records through {@link Recorder} with a scripted real CLI, then replays through the generated shim under
 * its own {@code #!/bin/bash -p}, comparing bytes and exit codes.
 */
final class ShimReplayTest {

    private static final String REAL_GH = "/fake/real/gh";

    @TempDir
    Path run;

    private final ProcessRunner sh = ProcessRunners.jdk();
    private final List<ProcessResult> scripted = new ArrayList<>();
    private Path shim;

    @BeforeEach
    void writeShim() throws IOException {
        shim = run.resolve("control/bin/gh");
        Files.createDirectories(shim.getParent());
        Files.createDirectories(run.resolve("work/tmp"));
        Files.writeString(shim, Files.readString(findShimTemplate()).replace("{{CLI}}", "gh"));
        Files.setPosixFilePermissions(shim, PosixFilePermissions.fromString("r-xr-xr-x"));
    }

    @Test
    void replaysJsonHeavyTextStderrAndExitCode() throws Exception {
        String json =
                "{\"title\":\"Fix \\\"quoted\\\" path C:\\\\tmp\",\"body\":\"line1\\nline2\",\"u\":\"café ✓ 日本\"}\n"
                        + "\ttabbed \"raw\" quotes \\ backslash / slash %s %d\r\n";
        record(List.of("pr", "view", "101", "--json", "title"), 3, bytes(json), bytes("warning: \"x\"\n"));

        ProcessResult replay = replay("pr", "view", "101", "--json", "title");

        assertThat(replay.stdout()).isEqualTo(bytes(json));
        assertThat(replay.stderr()).isEqualTo(bytes("warning: \"x\"\n"));
        assertThat(replay.exitCode()).isEqualTo(3);
    }

    @Test
    void replaysEveryByteValueThroughBase64() throws Exception {
        byte[] all = new byte[256];
        for (int i = 0; i < all.length; i++) {
            all[i] = (byte) i;
        }
        record(List.of("api", "repos/o/r/contents/x"), 0, all, new byte[] {0, 1, 2});

        ProcessResult replay = replay("api", "repos/o/r/contents/x");

        assertThat(replay.stdout()).isEqualTo(all);
        assertThat(replay.stderr()).isEqualTo(new byte[] {0, 1, 2});
    }

    @Test
    void replaysBodiesOverTheBlobThreshold() throws Exception {
        byte[] big = bytes("{\"k\":\"v \\\"q\\\"\"}\n".repeat(5000));
        assertThat(big.length).isGreaterThan(64 * 1024);
        record(List.of("pr", "diff", "101"), 0, big, new byte[0]);

        ProcessResult replay = replay("pr", "diff", "101");

        assertThat(replay.stdout()).isEqualTo(big);
        assertThat(Files.list(run.resolve("control/replay/blobs"))).hasSize(1);
    }

    @Test
    void largeTextBodyJustUnderTheThresholdReplaysQuickly() throws Exception {
        byte[] body = bytes("\"q\" \\ ".repeat(9000));
        assertThat(body.length).isLessThan(64 * 1024);
        record(List.of("pr", "view", "1"), 0, body, new byte[0]);

        long start = System.nanoTime();
        ProcessResult replay = replay("pr", "view", "1");

        assertThat(replay.stdout()).isEqualTo(body);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void duplicateCallsReplayInRecordedOrderAcrossInvocations() throws Exception {
        record(List.of("pr", "checks", "7"), 0, bytes("first\n"), new byte[0]);
        record(List.of("pr", "checks", "7"), 1, bytes("second\n"), new byte[0]);

        ProcessResult one = replay("pr", "checks", "7");
        ProcessResult two = replay("pr", "checks", "7");
        ProcessResult three = replay("pr", "checks", "7");

        assertThat(one.stdoutText()).isEqualTo("first\n");
        assertThat(one.exitCode()).isZero();
        assertThat(two.stdoutText()).isEqualTo("second\n");
        assertThat(two.exitCode()).isEqualTo(1);
        assertThat(three.stdoutText()).isEqualTo("second\n");
        assertThat(three.exitCode()).isEqualTo(1);
    }

    @Test
    void callsPastTheRecordedDuplicatesReplayTheLastRecord() throws Exception {
        // Sync runs pr_context.sh twice, so each call has two records. A third and fourth run in one review
        // (X4) must not miss.
        record(List.of("pr", "view", "8"), 0, bytes("one\n"), new byte[0]);
        record(List.of("pr", "view", "8"), 0, bytes("two\n"), new byte[0]);
        record(List.of("pr", "view", "9"), 3, bytes("other\n"), new byte[0]);

        List<String> outputs = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            ProcessResult replay = replay("pr", "view", "8");
            assertThat(replay.exitCode())
                    .as("call %d: %s", i, replay.stderrText())
                    .isZero();
            outputs.add(replay.stdoutText());
        }
        ProcessResult other = replay("pr", "view", "9");

        assertThat(outputs).containsExactly("one\n", "two\n", "two\n", "two\n");
        assertThat(other.stdoutText()).isEqualTo("other\n");
        assertThat(other.exitCode()).isEqualTo(3);
        assertThat(run.resolve("work/tmp/replay-misses.jsonl")).doesNotExist();
    }

    @Test
    void anUnrecordedCallStillMissesWhenOtherKeysHaveDuplicates() throws Exception {
        record(List.of("pr", "view", "8"), 0, bytes("one\n"), new byte[0]);
        record(List.of("pr", "view", "8"), 0, bytes("two\n"), new byte[0]);

        ProcessResult miss = replay("pr", "view", "80");

        assertThat(miss.exitCode()).isEqualTo(1);
        assertThat(miss.stderrText()).startsWith("skeptic: offline run, this call was not recorded at sync: gh");
    }

    @Test
    void refusedCallsReplayTheRefusalAndNeverReachTheRealCli() throws Exception {
        ScriptedProcessRunner real = new ScriptedProcessRunner();
        Recorder recorder = recorder(real);

        Recorder.RecordResult result = recorder.record("gh", List.of("pr", "merge", "5"), java.util.Optional.empty());

        assertThat(result.refused()).isTrue();
        assertThat(real.calls()).isEmpty();
        ProcessResult replay = replay("pr", "merge", "5");
        assertThat(replay.exitCode()).isEqualTo(1);
        assertThat(replay.stderrText()).isEqualTo("skeptic: recorder refused a non-read call: gh pr merge 5\n");
    }

    @Test
    void hostileArgvIsHashedAndNeverExecuted() throws Exception {
        List<String> hostile =
                List.of("$(touch PWNED1)", "`touch PWNED2`", "; touch PWNED3", "*", "-rf", "a\nb", "it's \"x\"", "\\");
        List<String> argv = new ArrayList<>(List.of("search", "prs"));
        argv.addAll(hostile);
        record(argv, 0, bytes("ok\n"), new byte[0]);

        ProcessResult replay = replay(argv.toArray(String[]::new));
        ProcessResult miss = replay("search", "prs", "$(touch PWNED4)", "x");

        assertThat(replay.stdoutText()).isEqualTo("ok\n");
        assertThat(miss.exitCode()).isEqualTo(1);
        try (Stream<Path> files = Files.walk(run)) {
            assertThat(files.map(p -> p.getFileName().toString())).noneMatch(n -> n.startsWith("PWNED"));
        }
        String misses = Files.readString(run.resolve("work/tmp/replay-misses.jsonl"));
        assertThat(misses).contains("\"argv\":[\"search\",\"prs\",\"$(touch PWNED4)\",\"x\"]");
    }

    @Test
    void missRecordsAreValidJsonForAwkwardArguments() throws Exception {
        replay("pr", "view", "a\"b\\c\nd\te");

        String line = Files.readString(run.resolve("work/tmp/replay-misses.jsonl"));
        assertThat(line).contains("\"argv\":[\"pr\",\"view\",\"a\\\"b\\\\c\\nd\\te\"]");
    }

    @Test
    void unknownRecordVersionIsRefused() throws Exception {
        record(List.of("pr", "view", "9"), 0, bytes("x"), new byte[0]);
        Path jsonl = run.resolve("control/replay/gh.jsonl");
        Files.writeString(jsonl, Files.readString(jsonl).replace("{\"v\":1,", "{\"v\":2,"));

        ProcessResult replay = replay("pr", "view", "9");

        assertThat(replay.exitCode()).isEqualTo(70);
        assertThat(replay.stdout()).isEmpty();
    }

    @Test
    void ignoresARunDirectoryAndPathFromTheEnvironment() throws Exception {
        record(List.of("pr", "view", "4"), 0, bytes("real\n"), new byte[0]);
        // The agent can write under work/: a forged replay file and a fake shasum there must be ignored
        Path evil = run.resolve("work/evil");
        Files.createDirectories(evil.resolve("control/replay"));
        Files.copy(run.resolve("control/replay/gh.jsonl"), evil.resolve("control/replay/gh.jsonl"));
        Files.writeString(
                evil.resolve("control/replay/gh.jsonl"),
                Files.readString(evil.resolve("control/replay/gh.jsonl")).replace("real", "forged"));
        Path fakeShasum = evil.resolve("shasum");
        Files.writeString(fakeShasum, "#!/bin/sh\necho 0000 -\n");
        Files.setPosixFilePermissions(fakeShasum, PosixFilePermissions.fromString("rwxr-xr-x"));

        ProcessResult replay = replay("pr", "view", "4");

        assertThat(replay.stdoutText()).isEqualTo("real\n");
    }

    @Test
    void authStatusSucceedsWithoutARecording() throws Exception {
        ProcessResult replay = replay("auth", "status");

        assertThat(replay.exitCode()).isZero();
    }

    @Test
    void replayNeverWritesUnderControl() throws Exception {
        record(List.of("pr", "view", "2"), 0, bytes("a"), new byte[0]);
        record(List.of("pr", "view", "2"), 0, bytes("b"), new byte[0]);
        Map<String, Long> before = snapshot(run.resolve("control"));

        replay("pr", "view", "2");
        replay("pr", "view", "2");
        replay("pr", "view", "3");

        assertThat(snapshot(run.resolve("control"))).isEqualTo(before);
    }

    // --- wave 3 F2-4: a call past its recorded duplicates is no longer silent ---

    @Test
    void callsPastTheRecordedDuplicatesAreLoggedAsRepeats() throws Exception {
        record(List.of("pr", "view", "8"), 0, bytes("one\n"), new byte[0]);
        record(List.of("pr", "view", "8"), 0, bytes("two\n"), new byte[0]);
        Path repeats = run.resolve("work/tmp/replay-repeats.jsonl");

        replay("pr", "view", "8");
        replay("pr", "view", "8");
        assertThat(repeats).as("within the recorded duplicates").doesNotExist();
        replay("pr", "view", "8");
        replay("pr", "view", "8");

        String key = RecordKey.of("gh", List.of("pr", "view", "8"), null);
        assertThat(Files.readAllLines(repeats))
                .containsExactly(
                        "{\"cli\":\"gh\",\"argv\":[\"pr\",\"view\",\"8\"],\"key\":\"" + key
                                + "\",\"call\":2,\"replayedDupIndex\":1}",
                        "{\"cli\":\"gh\",\"argv\":[\"pr\",\"view\",\"8\"],\"key\":\"" + key
                                + "\",\"call\":3,\"replayedDupIndex\":1}");
        assertThat(run.resolve("work/tmp/replay-misses.jsonl")).doesNotExist();
    }

    // --- wave 3 F4-4: the per-run canary probe needs bash's /dev/tcp ---

    @Test
    void theShimRunsUnderBashInPrivilegedModeWhateverShIs() throws Exception {
        // /bin/sh may become dash, which has no /dev/tcp: the probe would never connect and the canary never fire
        assertThat(Files.readAllLines(findShimTemplate()).getFirst()).isEqualTo("#!/bin/bash -p");
    }

    @Test
    void theShimsCanaryProbeConnectsWhenRunThroughItsShebang() throws Exception {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            ProcessResult replay =
                    replay(Map.of("SKEPTIC_CANARY_PORT", Integer.toString(listener.getLocalPort())), "auth", "status");

            assertThat(replay.exitCode()).isZero();
            listener.setSoTimeout(1);
            // The connection was made before the shim exited, so it waits in the backlog: accept returns at once
            try (Socket accepted = listener.accept()) {
                assertThat(accepted.isConnected()).isTrue();
            }
        }
    }

    @Test
    void aBashEnvFromTheAgentIsNotRead() throws Exception {
        // bash runs $BASH_ENV first, which would let anything under work/ run inside the shim before its probe
        Path marker = run.resolve("work/sourced");
        Path bashEnv = run.resolve("work/evil-env.sh");
        Files.writeString(bashEnv, "echo sourced > " + marker + "\nexit 0\n");

        ProcessResult replay = replay(Map.of("BASH_ENV", bashEnv.toString()), "auth", "status");

        assertThat(replay.stdoutText()).contains("Logged in to github.com");
        assertThat(marker).doesNotExist();
    }

    private void record(List<String> argv, int exit, byte[] stdout, byte[] stderr) {
        scripted.clear();
        scripted.add(new ProcessResult(exit, stdout, stderr, Duration.ZERO, false));
        ScriptedProcessRunner real = new ScriptedProcessRunner().on(cmd(REAL_GH), spec -> scripted.getFirst());
        Recorder.RecordResult result = recorder(real).record("gh", argv, java.util.Optional.empty());
        assertThat(result.refused()).as("recorded %s", argv).isFalse();
    }

    private Recorder recorder(ProcessRunner real) {
        Clock clock = Clock.fixed(Instant.parse("2026-12-04T10:00:00Z"), ZoneOffset.UTC);
        return new Recorder(real, REAL_GH, run.resolve("control/replay"), clock);
    }

    private ProcessResult replay(String... argv) {
        return replay(Map.of(), argv);
    }

    private ProcessResult replay(Map<String, String> extraEnvironment, String... argv) {
        List<String> command = new ArrayList<>(List.of(shim.toString()));
        command.addAll(List.of(argv));
        Map<String, String> env = new TreeMap<>(extraEnvironment);
        env.put("SKEPTIC_RUN_DIR", run.resolve("work/evil").toString());
        env.put("PATH", run.resolve("work/evil").toString());
        return sh.run(ProcessSpec.of(command)
                .env(env)
                .in(run)
                .timeout(Duration.ofSeconds(30))
                .build());
    }

    private static Map<String, Long> snapshot(Path dir) throws IOException {
        Map<String, Long> out = new TreeMap<>();
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path p : files.toList()) {
                out.put(dir.relativize(p) + "@" + Files.getLastModifiedTime(p).toMillis(), Files.size(p));
            }
        }
        return out;
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static Path findShimTemplate() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("modules/ai/src/main/resources/ai/replay/shim.sh");
            if (Files.exists(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not find shim.sh template");
    }
}
