package dev.joao.skeptic.app.wiring;

import static dev.joao.skeptic.app.api.jobs.GateHandler.await;
import static dev.joao.skeptic.core.testing.ScriptedProcessRunner.cmd;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.sync.SyncHandler;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;

/**
 * The real wiring, with only the process runner scripted: a SYNC enqueued over HTTP runs through
 * {@link SyncHandler} (refs, job clone, recording, snapshot, diff, facts) and its results land in the SQLite
 * snapshot and facts stores, visible through {@code /api/prs/{n}}. No git, gh or skill script runs.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(SyncWiringTest.Scripted.class)
class SyncWiringTest {

    private static final int PR = 5001;
    private static final String HEAD = "1".repeat(40);
    private static final String BASE_TIP = "2".repeat(40);
    private static final String MERGE_BASE = "3".repeat(40);
    private static final Path ROOT = tempDir();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        Path mainClone = ROOT.resolve("main");
        Files.createDirectories(mainClone.resolve(".git"));
        Path gh = ROOT.resolve("bin/gh");
        Files.createDirectories(gh.getParent());
        Files.writeString(gh, "#!/bin/sh\nexit 1\n");
        Files.setPosixFilePermissions(gh, PosixFilePermissions.fromString("rwxr-xr-x"));
        registry.add("skeptic.git.main-clone", mainClone::toString);
        registry.add("skeptic.sync.gh-path", gh::toString);
        registry.add(
                "skeptic.sync.linear-path", () -> ROOT.resolve("bin/no-linear").toString());
        registry.add("skeptic.run-root", () -> ROOT.resolve("runs").toString());
        registry.add("skeptic.skill-dir", () -> ROOT.resolve("skill").toString());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Scripted {
        @Bean
        @Primary
        ScriptedProcessRunner scriptedProcessRunner() {
            return new ScriptedProcessRunner()
                    .on(cmd("git", "fetch"), ProcessResult.ok(""))
                    .on(cmd("git", "rev-parse", "--verify", "refs/pull/" + PR + "/head"), ProcessResult.ok(HEAD + "\n"))
                    .on(
                            cmd("git", "rev-parse", "--verify", "refs/remotes/origin/master"),
                            ProcessResult.ok(BASE_TIP + "\n"))
                    .on(cmd("git", "merge-base", HEAD, BASE_TIP), ProcessResult.ok(MERGE_BASE + "\n"))
                    .on(cmd("git", "merge-base", BASE_TIP, HEAD), ProcessResult.ok(MERGE_BASE + "\n"))
                    .on(cmd("git", "merge-base", MERGE_BASE, HEAD), ProcessResult.ok(MERGE_BASE + "\n"))
                    .on(script("--markdown"), ProcessResult.ok("# PR " + PR + "\n"))
                    .on(script("--json"), ProcessResult.ok(snapshotJson()))
                    .on(cmd("git", "diff"), ProcessResult.ok(""))
                    .on(cmd("git"), ProcessResult.ok(""));
        }
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JobQueue queue;

    @Autowired
    JobHandlers handlers;

    @Autowired
    FactsStore facts;

    @Autowired
    ScriptedProcessRunner runner;

    @Test
    void syncIsRegisteredWithSettingsFromProperties() {
        assertThat(handlers.handler(JobType.SYNC)).containsInstanceOf(SyncHandler.class);
        assertThat(handlers.stages(JobType.SYNC))
                .containsExactly("refs", "job-clone", "recording", "snapshot", "diff", "facts");
    }

    @Test
    void aSyncEnqueuedOverHttpRunsThroughTheSyncHandler() throws IOException {
        Api api = new Api(mvc);
        Api.Response created = api.post("/api/jobs", "/api/jobs", "{\"type\":\"SYNC\",\"pr\":" + PR + "}");
        assertThat(created.status()).isEqualTo(202);
        JobId id = JobId.of(created.json().get("id").asString());

        await(
                "the sync to finish",
                () -> queue.findById(id).orElseThrow().status().isTerminal());
        JsonNode detail = api.get("/api/jobs/{id}", "/api/jobs/" + id).json();
        assertThat(detail.get("status").asString())
                .as("error: %s", detail.path("error").asString(""))
                .isEqualTo(JobStatus.SUCCEEDED.name());
        assertThat(StreamSupport.stream(detail.get("stages").spliterator(), false)
                        .map(s -> s.get("stage").asString() + "="
                                + s.get("status").asString())
                        .toList())
                .containsExactly(
                        "refs=succeeded",
                        "job-clone=succeeded",
                        "recording=succeeded",
                        "snapshot=succeeded",
                        "diff=succeeded",
                        "facts=succeeded");

        // The snapshot went to the SQLite store the PR API reads
        JsonNode pr = api.get("/api/prs/{n}", "/api/prs/" + PR).json();
        assertThat(pr.get("title").asString()).isEqualTo("Scripted sync");
        assertThat(pr.get("head").asString()).isEqualTo(HEAD);
        assertThat(pr.get("mergeBase").asString()).isEqualTo(MERGE_BASE);
        assertThat(pr.get("baseTip").asString()).isEqualTo(BASE_TIP);
        assertThat(pr.get("linearIds").get(0).asString()).isEqualTo("ENG-42");

        // And the tier 1 facts to the SQLite facts store
        FactsPack pack = facts.at(PrNumber.of(PR), CommitSha.of(HEAD)).orElseThrow();
        assertThat(pack.mergeBase().hex()).isEqualTo(MERGE_BASE);
        assertThat(pack.facts()).extracting(f -> f.kind()).contains(FactKind.CI_CHECK);

        // The skill's scripts ran from the configured skill directory, in the job clone under the run root
        Path scripts = ROOT.resolve("skill/scripts").toAbsolutePath();
        List<ProcessSpec> scriptCalls = runner.calls().stream()
                .filter(s -> s.command().getFirst().endsWith("pr_context.sh"))
                .toList();
        assertThat(scriptCalls).hasSize(2);
        assertThat(scriptCalls.getFirst().command().getFirst())
                .isEqualTo(scripts.resolve("pr_context.sh").toString());
        Path runDir = ROOT.resolve("runs").resolve(id.value());
        assertThat(scriptCalls.getFirst().workingDirectory()).isEqualTo(runDir.resolve("repo"));
        // with the recorders first on PATH, removed once recording ended
        assertThat(scriptCalls.getFirst().environment().get("PATH")).startsWith(runDir.resolve("sync/bin") + ":");
        assertThat(runDir.resolve("sync")).doesNotExist();
    }

    private static Predicate<ProcessSpec> script(String flag) {
        return spec -> spec.command().getFirst().endsWith("pr_context.sh")
                && spec.command().contains(flag);
    }

    private static String snapshotJson() {
        return """
                {"pr": %d, "title": "Scripted sync", "author": "someone", "state": "OPEN",
                 "url": "https://github.com/netspringio/netspring/pull/%d", "base_ref": "master",
                 "ci": [{"name": "build", "conclusion": "failure"}], "review_threads": [],
                 "linear_ids": ["ENG-42"], "stack": {"down": []}}
                """.formatted(PR, PR);
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-sync-wiring")
                    .toAbsolutePath()
                    .toRealPath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
