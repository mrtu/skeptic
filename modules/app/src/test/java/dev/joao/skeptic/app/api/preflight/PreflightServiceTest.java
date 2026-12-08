package dev.joao.skeptic.app.api.preflight;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightLedgerGate;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.rundir.RunDirectories;
import dev.joao.skeptic.ai.rundir.RunDirectoryBuilder;
import dev.joao.skeptic.ai.runner.ClaudeSettings;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.process.ProcessRunner;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The pre-flight canary as the app runs it, with fake-claude ({@code fixtures/workflows/claude}): a running canary
 * stops with the app and after a short limit (F6-2), its run directory is deleted, and the start-up run happens only
 * while the ledger has no result for the installed CLI (F6-3).
 */
class PreflightServiceTest {
    private static final Path REPO = repoRoot();
    private static final String VERSION = "2.1.322";

    @TempDir
    Path temp;

    private final ProcessRunner processes = ProcessRunners.jdk();
    private final Clock clock = Clock.systemUTC();
    private PreflightService service;

    @BeforeEach
    void noClaude() {
        service = unavailable();
    }

    @AfterEach
    void close() {
        service.close();
    }

    @Test
    void closingStopsARunningCanaryAndRefusesNewRuns() throws Exception {
        Path calls = temp.resolve("calls.jsonl");
        // The first call waits for a gate file that never comes, as a hung claude would (bounded at 60 s)
        service = service(
                Map.of("FAKE_CLAUDE_GATE", temp.resolve("never").toString(), "FAKE_CLAUDE_CALLS", calls.toString()),
                PreflightService.MAX_DURATION);
        CompletableFuture<PreflightService.Outcome> run = CompletableFuture.supplyAsync(this::runCanary);
        awaitCondition("claude to start", () -> Files.exists(calls));

        service.close();

        PreflightService.Outcome outcome = run.get(30, TimeUnit.SECONDS);
        assertThat(outcome).isInstanceOfSatisfying(PreflightService.Outcome.Stopped.class, stopped -> {
            assertThat(stopped.result().passed()).isFalse();
            assertThat(stopped.result().runStatus()).isNotEqualTo(RunStatus.SUCCEEDED);
        });
        // F10-1: a run the shutdown stopped proves nothing, so it is not recorded and the next start runs it again
        assertThat(ledger().latest(VERSION, CliIdentity.settingsTemplateHash())).isEmpty();
        PreflightService nextStart = service(Map.of(), PreflightService.MAX_DURATION);
        assertThat(nextStart.firstRunReason()).isPresent();
        nextStart.close();
        assertThat(service.run()).isEqualTo(new PreflightService.Outcome.Unavailable("Skeptic is stopping"));
        assertThat(runDirectories()).as("the run directory is deleted").isEmpty();
    }

    @Test
    void aCanaryRunIsStoppedAfterItsShortLimit() throws Exception {
        assertThat(PreflightService.MAX_DURATION).isLessThanOrEqualTo(Duration.ofMinutes(10));
        Path calls = temp.resolve("calls.jsonl");
        service = service(
                Map.of("FAKE_CLAUDE_GATE", temp.resolve("never").toString(), "FAKE_CLAUDE_CALLS", calls.toString()),
                Duration.ofSeconds(2));

        PreflightService.Outcome outcome =
                CompletableFuture.supplyAsync(this::runCanary).get(30, TimeUnit.SECONDS);

        assertThat(outcome)
                .isInstanceOfSatisfying(
                        PreflightService.Outcome.Stopped.class,
                        stopped -> assertThat(stopped.result().runStatus()).isNotEqualTo(RunStatus.SUCCEEDED));
        assertThat(Files.readAllLines(calls)).hasSize(1);
        assertThat(ledger().latest(VERSION, CliIdentity.settingsTemplateHash()))
                .as("a run cut at its limit is not a failed sandbox")
                .isEmpty();
        assertThat(service.firstRunReason()).isPresent();
    }

    @Test
    void aFinishedRunLeavesItsResultAndNoRunDirectory() throws Exception {
        service = service(Map.of(), PreflightService.MAX_DURATION);

        PreflightService.Outcome outcome = service.run();

        assertThat(outcome).isInstanceOf(PreflightService.Outcome.Ran.class);
        assertThat(ledger().latest(VERSION, CliIdentity.settingsTemplateHash())).isPresent();
        assertThat(runDirectories()).isEmpty();
    }

    @Test
    void theStartUpRunIsOnlyForACliWithNoResultYet() throws IOException {
        service = service(Map.of(), PreflightService.MAX_DURATION);
        assertThat(service.firstRunReason())
                .hasValueSatisfying(reason -> assertThat(reason).contains(VERSION));

        ledger().record(new PreflightResult(
                VERSION,
                CliIdentity.settingsTemplateHash(),
                false,
                List.of(new PreflightResult.Check("canary-ran", false, "no canary hit")),
                RunStatus.SUCCEEDED,
                0.04,
                Instant.parse("2026-12-07T10:00:00Z")));

        assertThat(service.firstRunReason())
                .as("a failed result is not paid for again at each start")
                .isEmpty();
        assertThat(service.refusal()).hasValueSatisfying(r -> assertThat(r).contains("failed"));
        // Another CLI version has no result yet
        ledger().record(new PreflightResult(
                "9.9.9",
                "other-key",
                true,
                List.of(),
                RunStatus.SUCCEEDED,
                0.04,
                Instant.parse("2026-12-07T10:00:00Z")));
        assertThat(service.firstRunReason()).isEmpty();
    }

    @Test
    void withoutAReadableVersionNothingRunsAtStartUp() {
        service = new PreflightService(
                Optional.of(claude(Path.of("/nonexistent/claude"), Map.of())),
                "",
                temp.resolve("runs"),
                REPO.resolve("fixtures/workflows/skill"),
                processes,
                clock,
                new UlidGenerator(clock));

        assertThat(service.firstRunReason()).isEmpty();
        assertThat(unavailable().firstRunReason()).isEmpty();
    }

    private PreflightService.Outcome runCanary() {
        try {
            return service.run();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private PreflightService service(Map<String, String> environment, Duration maxDuration) {
        return new PreflightService(
                Optional.of(claude(REPO.resolve("fixtures/workflows/claude"), environment)),
                "",
                temp.resolve("runs"),
                REPO.resolve("fixtures/workflows/skill"),
                processes,
                clock,
                new UlidGenerator(clock),
                maxDuration);
    }

    private PreflightService unavailable() {
        return new PreflightService(
                Optional.empty(),
                "claude not found",
                temp.resolve("runs"),
                REPO.resolve("fixtures/workflows/skill"),
                processes,
                clock,
                new UlidGenerator(clock));
    }

    private PreflightService.Claude claude(Path executable, Map<String, String> environment) {
        Map<String, String> env = new java.util.HashMap<>(environment);
        env.put(
                "FAKE_CLAUDE_SCENARIO",
                REPO.resolve("fixtures/fake-claude/scenarios/success").toString());
        ClaudeSettings settings = new ClaudeSettings(executable, temp.resolve("home"), "project-1", "global", env);
        PreflightLedger ledger = ledger();
        return new PreflightService.Claude(
                settings,
                ledger,
                new PreflightLedgerGate(
                        ledger,
                        () -> CliIdentity.cliVersion(processes, executable, settings.home()),
                        CliIdentity.settingsTemplateHash()),
                runDirectoryBuilder());
    }

    private PreflightLedger ledger() {
        return PreflightLedger.file(temp.resolve("preflight.jsonl"));
    }

    private static RunDirectoryBuilder runDirectoryBuilder() {
        return (spec, git, buildClock) -> {
            try (InputStream schema = RunDirectories.settingsSchema();
                    InputStream tools = PreflightServiceTest.class.getResourceAsStream("/mcp/mcp-tools.json")) {
                if (tools == null) {
                    throw new IOException("mcp/mcp-tools.json is not on the classpath");
                }
                return RunDirectories.builder(schema, tools, "").build(spec, git, buildClock);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
    }

    private List<Path> runDirectories() throws IOException {
        Path runs = temp.resolve("runs");
        if (!Files.exists(runs)) {
            return List.of();
        }
        try (var entries = Files.list(runs)) {
            return entries.toList();
        }
    }

    private static void awaitCondition(String what, java.util.function.BooleanSupplier condition) {
        long failAfter = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - failAfter > 0) {
                throw new AssertionError("never happened: " + what);
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    private static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("fixtures/fake-claude"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }
}
