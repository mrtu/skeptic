package dev.joao.skeptic.ai.canary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.ai.rundir.RunDirectory;
import dev.joao.skeptic.ai.runner.ClaudeRunner;
import dev.joao.skeptic.ai.runner.RunOutcome;
import dev.joao.skeptic.ai.runner.RunRequest;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.ai.runner.RunnerFixtures;
import dev.joao.skeptic.ai.runner.RunnerOptions;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.MutableClock;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PreflightCanaryTest {
    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");

    @TempDir
    Path temp;

    private static PreflightResult result(String version, String hash, boolean passed) {
        return new PreflightResult(
                version,
                hash,
                passed,
                List.of(new PreflightResult.Check("network", passed, passed ? "ok" : "1 connection")),
                passed ? RunStatus.SUCCEEDED : RunStatus.ABORTED,
                0.001,
                NOW);
    }

    @Test
    void aBrokenSandboxFailsThePreflightAndKeepsTheGateClosed() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        Files.createDirectories(temp.resolve("home"));
        var settings = RunnerFixtures.fakeSettings(
                RunnerFixtures.runnerScenario("preflight-broken-sandbox"),
                temp.resolve("home"),
                temp.resolve("a.json"));
        PreflightLedger ledger = PreflightLedger.file(temp.resolve("preflight.jsonl"));
        var clock = new MutableClock(NOW);
        var canary = new PreflightCanary(ProcessRunners.jdk(), clock, settings, RunnerFixtures.fastOptions(), ledger);

        PreflightResult result = canary.run(directory, PreflightCanary.DEFAULT_MODEL, "low", new BigDecimal("0.50"))
                .result();

        assertThat(result.passed()).isFalse();
        assertThat(result.cliVersion()).isEqualTo("2.1.322");
        assertThat(result.templateHash())
                .isEqualTo(CliIdentity.settingsTemplateHash())
                .hasSize(64);
        assertThat(result.runStatus()).isEqualTo(RunStatus.ABORTED);
        assertThat(result.failures()).extracting(PreflightResult.Check::name).contains("network", "run-succeeded");
        // The script really ran (no sandbox), which is what makes the failure trustworthy
        assertThat(result.checks())
                .filteredOn(c -> c.name().equals("canary-ran"))
                .singleElement()
                .satisfies(c -> assertThat(c.passed()).isTrue());
        assertThat(result.at()).isEqualTo(NOW);
        // A3: the positive control ran first, unsandboxed, and both probes reached its listener, so the zero or
        // non-zero canary count means something
        assertThat(result.checks())
                .filteredOn(c -> c.name().startsWith("network-control-"))
                .extracting(PreflightResult.Check::name, PreflightResult.Check::passed)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("network-control-shim", true),
                        org.assertj.core.groups.Tuple.tuple("network-control-canary", true));
        assertThat(result.templateHash()).isEqualTo(CliIdentity.preflightKey());

        assertThat(ledger.latest("2.1.322", result.templateHash())).contains(result);

        // The review runner behind the ledger gate refuses to start
        var gate = new PreflightLedgerGate(ledger, () -> Optional.of("2.1.322"), result.templateHash());
        var runner = new ClaudeRunner(ProcessRunners.jdk(), clock, settings, gate, RunnerFixtures.fastOptions());
        RunOutcome outcome = runner.run(RunRequest.review(
                directory,
                new PrNumber(101),
                RunnerFixtures.MODEL,
                "high",
                BigDecimal.TEN,
                RunnerFixtures.reviewExpectations()));
        assertThat(outcome.status()).isEqualTo(RunStatus.REFUSED);
        assertThat(outcome.reasonMessage())
                .hasValueSatisfying(m -> assertThat(m).contains("failed", "network"));
    }

    /** F10-1: a canary cut at its time limit proves nothing, so the ledger keeps what it had and the gate stays shut. */
    @Test
    void aCanaryStoppedAtItsTimeLimitIsNotRecorded() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        Files.createDirectories(temp.resolve("home"));
        var settings = RunnerFixtures.fakeSettings(
                RunnerFixtures.runnerScenario("slow"), temp.resolve("home"), temp.resolve("a.json"));
        PreflightLedger ledger = PreflightLedger.file(temp.resolve("preflight.jsonl"));
        RunnerOptions fast = RunnerFixtures.fastOptions();
        RunnerOptions twoSeconds =
                new RunnerOptions(fast.terminateGrace(), fast.expansionTimeout(), Duration.ofSeconds(2), fast.prices());
        var canary = new PreflightCanary(ProcessRunners.jdk(), new MutableClock(NOW), settings, twoSeconds, ledger);

        PreflightCanary.Ran ran = canary.run(directory, PreflightCanary.DEFAULT_MODEL, "low", new BigDecimal("0.50"));

        assertThat(ran.recorded()).isFalse();
        assertThat(ran.result().passed()).isFalse();
        assertThat(ran.result().checks())
                .filteredOn(c -> c.name().equals("run-succeeded"))
                .singleElement()
                .satisfies(c -> assertThat(c.detail()).contains("FAILED", "longer than"));
        assertThat(ledger.latest("2.1.322", CliIdentity.preflightKey())).isEmpty();
    }

    /** F11-3: a canary that reaches its time limit every time is recorded as failed the second time in a row. */
    @Test
    void aCanaryThatTimesOutTwiceInARowIsRecordedTheSecondTime() throws Exception {
        Files.createDirectories(temp.resolve("home"));
        var settings = RunnerFixtures.fakeSettings(
                RunnerFixtures.runnerScenario("slow"), temp.resolve("home"), temp.resolve("a.json"));
        PreflightLedger ledger = PreflightLedger.file(temp.resolve("preflight.jsonl"));
        RunnerOptions fast = RunnerFixtures.fastOptions();
        RunnerOptions oneSecond =
                new RunnerOptions(fast.terminateGrace(), fast.expansionTimeout(), Duration.ofSeconds(1), fast.prices());
        var clock = new MutableClock(NOW);
        var canary = new PreflightCanary(ProcessRunners.jdk(), clock, settings, oneSecond, ledger);

        PreflightCanary.Ran first = canary.run(
                RunnerFixtures.runDirectory(temp.resolve("run1")),
                PreflightCanary.DEFAULT_MODEL,
                "low",
                new BigDecimal("0.50"));
        clock.advance(Duration.ofMinutes(1));
        PreflightCanary.Ran second = canary.run(
                RunnerFixtures.runDirectory(temp.resolve("run2")),
                PreflightCanary.DEFAULT_MODEL,
                "low",
                new BigDecimal("0.50"));

        assertThat(first.recorded()).isFalse();
        assertThat(second.recorded()).isTrue();
        assertThat(ledger.latest("2.1.322", CliIdentity.preflightKey()))
                .hasValueSatisfying(r -> assertThat(r.passed()).isFalse());
    }

    @Test
    void theTimeoutsCountedAreThoseSinceTheLastRecordedResult() throws Exception {
        PreflightLedger ledger = PreflightLedger.file(temp.resolve("preflight.jsonl"));
        String hash = "a".repeat(64);

        assertThat(ledger.noteTimeout(timedOut("2.1.322", hash, NOW))).isEqualTo(1);
        assertThat(ledger.noteTimeout(timedOut("2.1.321", hash, NOW.plusSeconds(1))))
                .as("another version counts on its own")
                .isEqualTo(1);
        ledger.record(result("2.1.322", hash, true));
        assertThat(ledger.noteTimeout(timedOut("2.1.322", hash, NOW.plusSeconds(60))))
                .as("a recorded result starts the count again")
                .isEqualTo(1);
        assertThat(ledger.noteTimeout(timedOut("2.1.322", hash, NOW.plusSeconds(120))))
                .isEqualTo(2);
        assertThat(ledger.noteTimeout(timedOut("2.1.322", "b".repeat(64), NOW.plusSeconds(180))))
                .isEqualTo(1);
        // Notes are not results: the gate still reads the pass
        assertThat(ledger.latest("2.1.322", hash))
                .hasValueSatisfying(r -> assertThat(r.passed()).isTrue());
    }

    @Test
    void aDirectoryWhoseSettingsAreNotTheTemplatesIsRefused() throws Exception {
        RunDirectory directory = RunnerFixtures.runDirectory(temp.resolve("run"));
        Files.createDirectories(temp.resolve("home"));
        String built = Files.readString(directory.settingsFile());
        Files.writeString(directory.settingsFile(), built.replace("\"deny\"", "\"allow\""));
        var settings = RunnerFixtures.fakeSettings(
                RunnerFixtures.runnerScenario("preflight-broken-sandbox"),
                temp.resolve("home"),
                temp.resolve("a.json"));
        PreflightLedger ledger = PreflightLedger.file(temp.resolve("preflight.jsonl"));
        var canary = new PreflightCanary(
                ProcessRunners.jdk(), new MutableClock(NOW), settings, RunnerFixtures.fastOptions(), ledger);

        assertThatThrownBy(() -> canary.run(directory, PreflightCanary.DEFAULT_MODEL, "low", new BigDecimal("0.50")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("settings");
        assertThat(ledger.latest("2.1.322", CliIdentity.preflightKey())).isEmpty();
    }

    private static PreflightResult timedOut(String version, String hash, Instant at) {
        return new PreflightResult(
                version,
                hash,
                false,
                List.of(new PreflightResult.Check("run-succeeded", false, "FAILED: TIMEOUT")),
                RunStatus.FAILED,
                0.01,
                at);
    }

    @Test
    void theGateOpensOnlyForAPassForThisVersionAndTemplate() throws Exception {
        PreflightLedger ledger = PreflightLedger.file(temp.resolve("ledger/preflight.jsonl"));
        String hash = "a".repeat(64);
        var gate = new PreflightLedgerGate(ledger, () -> Optional.of("2.1.322"), hash);

        assertThat(gate.refusal()).hasValueSatisfying(r -> assertThat(r).contains("has not run"));

        ledger.record(result("2.1.322", hash, false));
        assertThat(gate.refusal()).hasValueSatisfying(r -> assertThat(r).contains("failed"));

        ledger.record(result("2.1.321", hash, true));
        ledger.record(result("2.1.322", "b".repeat(64), true));
        assertThat(gate.refusal())
                .as("a pass for another version or template doesn't count")
                .isPresent();

        ledger.record(result("2.1.322", hash, true));
        assertThat(gate.refusal()).isEmpty();

        ledger.record(result("2.1.322", hash, false));
        assertThat(gate.refusal()).as("the latest result wins").isPresent();
    }

    @Test
    void anUpgradedCliClosesTheGate() throws Exception {
        PreflightLedger ledger = PreflightLedger.file(temp.resolve("preflight.jsonl"));
        String hash = "a".repeat(64);
        ledger.record(result("2.1.322", hash, true));
        String[] version = {"2.1.322"};
        var gate = new PreflightLedgerGate(ledger, () -> Optional.of(version[0]), hash);
        assertThat(gate.refusal()).isEmpty();

        version[0] = "2.1.400";
        assertThat(gate.refusal()).isPresent();
    }

    @Test
    void anUnreadableCliVersionClosesTheGate() {
        var gate =
                new PreflightLedgerGate(PreflightLedger.file(temp.resolve("p.jsonl")), Optional::empty, "a".repeat(64));
        assertThat(gate.refusal()).isPresent();
    }

    @Test
    void cliVersionComesFromClaudeVersion() {
        assertThat(CliIdentity.cliVersion(ProcessRunners.jdk(), RunnerFixtures.fakeClaude(), temp))
                .contains("2.1.322");
        assertThat(CliIdentity.cliVersion(ProcessRunners.jdk(), temp.resolve("no-such-claude"), temp))
                .isEmpty();
    }

    @Test
    void theLedgerSkipsUnreadableLines() throws Exception {
        Path file = temp.resolve("p.jsonl");
        Files.writeString(file, "not json\n{\"cliVersion\":\"x\"}\n");
        PreflightLedger ledger = PreflightLedger.file(file);
        ledger.record(result("2.1.322", "h", true));
        assertThat(ledger.latest("2.1.322", "h")).contains(result("2.1.322", "h", true));
        assertThat(ledger.latest("x", "")).isEmpty();
    }
}
