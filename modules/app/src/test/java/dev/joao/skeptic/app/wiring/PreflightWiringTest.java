package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.canary.CliIdentity;
import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.runner.RunStatus;
import dev.joao.skeptic.app.api.preflight.PreflightService;
import dev.joao.skeptic.app.security.SessionTokenFilter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * FIX-6 C3: the installed app can run the pre-flight canary. With {@code skeptic.review.preflight-at-start-up} it
 * runs at start-up when the CLI version and pre-flight key have no result yet (F6-3), and
 * {@code POST /api/preflight} runs it on request. Both record the result in the
 * ledger the review gate reads. fake-claude plays the {@code success} trace, which is not a sandbox self-test, so
 * the canary fails: what matters here is that it ran with the review's settings and was recorded.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PreflightWiringTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Path ROOT = tempDir();
    private static final Path REPO_ROOT = repoRoot();
    private static final Path LEDGER = ROOT.resolve("preflight.jsonl");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("skeptic.run-root", () -> ROOT.resolve("runs").toString());
        registry.add(
                "skeptic.skill-dir",
                () -> REPO_ROOT.resolve("fixtures/workflows/skill").toString());
        registry.add(
                "skeptic.review.claude-path",
                () -> REPO_ROOT.resolve("fixtures/workflows/claude").toString());
        registry.add("skeptic.review.preflight-ledger", LEDGER::toString);
        registry.add(
                "skeptic.review.user-claude-md",
                () -> ROOT.resolve("no-claude-md").toString());
        registry.add(
                "skeptic.review.extra-environment.FAKE_CLAUDE_SCENARIO",
                () -> REPO_ROOT
                        .resolve("fixtures/fake-claude/scenarios/success")
                        .toString());
        registry.add("skeptic.review.preflight-at-start-up", () -> "true");
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PreflightWiring.PreflightAtStartUp atStartUp;

    @Test
    void withNoPassingResultTheCanaryRunsAtStartUpAndIsRecorded() throws Exception {
        Thread thread = atStartUp.thread().orElseThrow(() -> new AssertionError("no canary started"));
        assertThat(thread.join(Duration.ofSeconds(90)))
                .as("the start-up canary ended")
                .isTrue();

        assertThat(results()).isPositive();
        PreflightResult first = PreflightLedger.file(LEDGER)
                .latest("2.1.322", CliIdentity.settingsTemplateHash())
                .orElseThrow();
        assertThat(first.cliVersion()).isEqualTo("2.1.322");
        assertThat(first.templateHash()).isEqualTo(CliIdentity.settingsTemplateHash());
        assertThat(first.runStatus()).isEqualTo(RunStatus.SUCCEEDED);
        assertThat(first.passed()).isFalse();
        assertThat(first.failures()).extracting(PreflightResult.Check::name).contains("canary-ran");
        // F6-3: the run directory went with the run
        try (Stream<Path> runs = Files.list(ROOT.resolve("runs"))) {
            assertThat(runs.map(p -> p.getFileName().toString()))
                    .noneSatisfy(name -> assertThat(name).startsWith("preflight-"));
        }
    }

    @Test
    void postPreflightRunsTheCanaryAndAnswersWithItsResult() throws Exception {
        atStartUp.thread().orElseThrow().join(Duration.ofSeconds(90));
        int before = results();

        MvcTestResult result = mvc.post()
                .uri("/api/preflight")
                .header("Host", "127.0.0.1:7779")
                .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken())
                .exchange();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = JSON.readTree(result.getResponse().getContentAsString());
        assertThat(body.get("passed").asBoolean()).isFalse();
        assertThat(body.get("cliVersion").asString()).isEqualTo("2.1.322");
        assertThat(body.get("templateHash").asString()).isEqualTo(CliIdentity.settingsTemplateHash());
        List<String> checks = new java.util.ArrayList<>();
        body.get("checks").forEach(c -> checks.add(c.get("name").asString()));
        assertThat(checks).contains("run-succeeded", "canary-ran", "network", "secret-not-leaked");
        assertThat(results()).isEqualTo(before + 1);
    }

    @Test
    void postPreflightNeedsTheSessionToken() {
        MvcTestResult result = mvc.post()
                .uri("/api/preflight")
                .header("Host", "127.0.0.1:7779")
                .exchange();

        assertThat(result.getResponse().getStatus()).isEqualTo(403);
    }

    @Test
    void theStartUpRunIsOffByDefaultAndSkippedWhenAnyResultExists() throws IOException {
        Path ledger = ROOT.resolve("failed.jsonl");
        PreflightLedger.file(ledger)
                .record(new PreflightResult(
                        "2.1.322",
                        CliIdentity.settingsTemplateHash(),
                        false,
                        List.of(new PreflightResult.Check("canary-ran", false, "no canary hit")),
                        RunStatus.SUCCEEDED,
                        0.04,
                        Instant.parse("2026-12-07T10:00:00Z")));
        PreflightService none = service(ROOT.resolve("empty.jsonl"));
        PreflightService failed = service(ledger);

        PreflightWiring.PreflightAtStartUp off = new PreflightWiring.PreflightAtStartUp(false, none);
        off.start();
        PreflightWiring.PreflightAtStartUp afterAFailure = new PreflightWiring.PreflightAtStartUp(true, failed);
        afterAFailure.start();

        assertThat(off.thread()).as("switched off").isEmpty();
        assertThat(afterAFailure.thread())
                .as("F6-3: a failed result is not paid for again at each start")
                .isEmpty();
        assertThat(off.isRunning()).isTrue();
        assertThat(none.firstRunReason()).as("the run the switch would start").isPresent();
    }

    private static PreflightService service(Path ledgerFile) {
        dev.joao.skeptic.ai.runner.ClaudeSettings settings = new dev.joao.skeptic.ai.runner.ClaudeSettings(
                REPO_ROOT.resolve("fixtures/workflows/claude"), ROOT, "p", "global", java.util.Map.of());
        PreflightLedger ledger = PreflightLedger.file(ledgerFile);
        PreflightService.Claude claude =
                new PreflightService.Claude(settings, ledger, () -> Optional.of("closed"), (spec, git, clock) -> {
                    throw new AssertionError("no run directory may be built");
                });
        return new PreflightService(
                Optional.of(claude),
                "",
                ROOT.resolve("unused-runs"),
                ROOT,
                dev.joao.skeptic.cli.ProcessRunners.jdk(),
                java.time.Clock.fixed(Instant.parse("2026-12-07T10:00:00Z"), java.time.ZoneOffset.UTC),
                new dev.joao.skeptic.core.id.UlidGenerator(
                        java.time.Clock.fixed(Instant.parse("2026-12-07T10:00:00Z"), java.time.ZoneOffset.UTC)));
    }

    /** How many results the ledger holds: one JSON line each. */
    private static int results() throws IOException {
        return Files.exists(LEDGER) ? Files.readAllLines(LEDGER).size() : 0;
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-preflight-wiring").toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Path repoRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            if (Files.exists(current.resolve("settings.gradle.kts"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("repository root not found");
    }
}
