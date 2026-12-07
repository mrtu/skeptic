package dev.joao.skeptic.workflows.sync;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.replay.ReplayRecord;
import dev.joao.skeptic.ai.replay.ReplayRecords;
import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.store.ModuleSchema;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.internal.snapshot.SqlitePrSnapshots;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Sync with the user's real skill scripts over the fixture repository and a fake {@code gh}: the snapshot, the replay
 * records and the tier 1 facts exist, a PR's planted Python modules never run, and the agent's own calls, run exactly
 * as {@code SKILL.md} gives them, replay through AI-1's shim with no misses.
 *
 * <p>Tagged "skill" because it needs {@code ~/.claude-optz/skills/code-review/scripts}, read in place.
 */
@Tag("skill")
final class SyncIntegrationTest {

    @TempDir
    Path tempDir;

    private TestDatabase db;
    private SyncFixture fixture;
    private Path skillScripts;

    @BeforeEach
    void setUp() {
        db = TestDatabase.create(new ModuleSchema("store", 1), WorkflowsModule.SCHEMA);
        fixture = SyncFixture.create(tempDir);
        String skillDir = System.getenv("SKEPTIC_SKILL_DIR");
        if (skillDir == null || skillDir.isBlank()) {
            skillDir = System.getProperty("user.home") + "/.claude-optz/skills/code-review";
        }
        skillScripts = Path.of(skillDir, "scripts");
        assertThat(skillScripts.resolve("pr_context.sh"))
                .as("this test needs the user's skill scripts")
                .exists();
    }

    @AfterEach
    void tearDown() {
        db.close();
    }

    @Test
    void syncRecordsWhatTheAgentReplaysAndNeverRunsPlantedModules() throws Exception {
        Path marker = tempDir.resolve("pwned");
        CommitSha head = fixture.plantHostileHead(marker);
        JobId job = JobId.of("01JDSYNC0000000000000000S1");
        PrSnapshots snapshots = new SqlitePrSnapshots(db.dataSource());
        InMemoryFactsStore facts = new InMemoryFactsStore();

        sync(job, snapshots, facts, Optional.empty());

        assertThat(marker).as("a planted module ran during sync").doesNotExist();
        PrSnapshot pr = snapshots.latest(PrNumber.of(101)).orElseThrow();
        assertThat(pr.head()).isEqualTo(head);
        assertThat(pr.mergeBase()).isEqualTo(fixture.sha("pr101.merge_base"));

        // The tier 1 facts pack, not an empty one
        FactsPack pack = facts.at(pr.pr(), pr.head()).orElseThrow();
        assertThat(pack.facts()).extracting(Fact::kind).contains(FactKind.SIZE, FactKind.FILE_CLASS);

        Path runDir = fixture.runDir(job);
        List<ReplayRecord> records = ReplayRecords.read(runDir.resolve("control/replay/gh.jsonl"));
        assertThat(records).isNotEmpty().noneMatch(ReplayRecord::isRefused);
        assertThat(runDir.resolve("sync")).doesNotExist();

        // The agent's preamble call from SKILL.md, against the fake gh, then through the shim alone
        Path agentDir = runDir.resolve("repo");
        ProcessResult expected =
                agentRun(agentDir, fixture.fakeGh().getParent(), runDir, "pr_context.sh", "101", "--markdown");
        assertThat(expected.exitCode()).as(expected.stderrText()).isZero();
        Path controlBin = installShim(runDir);
        ProcessResult replayed = agentRun(agentDir, controlBin, runDir, "pr_context.sh", "101", "--markdown");

        assertThat(replayed.exitCode()).as(replayed.stderrText()).isZero();
        assertThat(replayed.stdoutText()).contains("101").isEqualTo(expected.stdoutText());
        assertThat(runDir.resolve("work/tmp/replay-misses.jsonl")).doesNotExist();
    }

    @Test
    void aReReviewReplaysTheAgentsRebaseCheckWithNoMisses() throws Exception {
        CommitSha oldBase = fixture.sha("pr101.merge_base");
        CommitSha oldHead = fixture.sha("pr101.head");
        fixture.movePrHead(101, fixture.sha("pr101.rereview"));
        Path reviews = tempDir.resolve("pr-analysis");
        SyncFixture.write(reviews.resolve("NO-ISSUE_pr_101_review.md"), SyncRecordingTest.reviewFile(oldHead, oldBase));
        JobId job = JobId.of("01JDSYNC0000000000000000S2");

        sync(job, new SqlitePrSnapshots(db.dataSource()), new InMemoryFactsStore(), Optional.of(reviews));

        Path runDir = fixture.runDir(job);
        Path controlBin = installShim(runDir);
        // SKILL.md: rebase_check.sh <PR> --old-base <Base SHA row> --old-head <Reviewed at head row>
        ProcessResult replayed = agentRun(
                runDir.resolve("repo"),
                controlBin,
                runDir,
                "rebase_check.sh",
                "101",
                "--old-base",
                oldBase.hex(),
                "--old-head",
                oldHead.hex());

        assertThat(replayed.exitCode()).as(replayed.stderrText()).isEqualTo(1);
        assertThat(replayed.stdoutText()).startsWith("SUBSTANTIVE\n");
        assertThat(runDir.resolve("work/tmp/replay-misses.jsonl")).doesNotExist();
        // A third run of the preamble in one review still replays (X4)
        for (int i = 0; i < 3; i++) {
            ProcessResult again =
                    agentRun(runDir.resolve("repo"), controlBin, runDir, "pr_context.sh", "101", "--markdown");
            assertThat(again.exitCode()).as(again.stderrText()).isZero();
        }
        assertThat(runDir.resolve("work/tmp/replay-misses.jsonl")).doesNotExist();
    }

    private void sync(JobId job, PrSnapshots snapshots, InMemoryFactsStore facts, Optional<Path> reviews)
            throws Exception {
        MutableClock clock = new MutableClock();
        GitModule git = new GitModule(fixture.runner);
        InMemoryFindings findings = new InMemoryFindings(
                git.objects(fixture.main), git.diffs(fixture.main), new UlidGenerator(clock, new Random(42)));
        SyncSettings fakes = fixture.settings(fixture.fakeGh(), Optional.empty(), reviews);
        SyncSettings settings = new SyncSettings(
                fakes.ghPath(),
                fakes.linearPath(),
                skillScripts,
                fakes.githubRepoUrl(),
                fakes.mainClonePath(),
                fakes.runBaseDir(),
                fakes.javaExecutable(),
                fakes.recorderClasspath(),
                fakes.recorderMainClass(),
                fakes.reviewsDir());
        SyncHandler handler = fixture.handler(settings, snapshots, FactsBuilder.tier1(findings, clock), facts);
        TestJobContext context = new TestJobContext();

        handler.handle(
                job, SyncParams.serialise(new SyncParams(PrNumber.of(101), null, null, "master", List.of())), context);

        assertThat(context.stages().keySet()).containsExactlyElementsOf(handler.stages());
    }

    /** AI-1's replay shim where the run directory builder puts it ({@code control/bin/gh}). */
    private static Path installShim(Path runDir) throws Exception {
        Path controlBin = runDir.resolve("control/bin");
        Files.createDirectories(controlBin);
        Path shim = controlBin.resolve("gh");
        Files.writeString(shim, Files.readString(findShimTemplate()).replace("{{CLI}}", "gh"));
        Files.setPosixFilePermissions(shim, PosixFilePermissions.fromString("rwxr-xr-x"));
        return controlBin;
    }

    /**
     * Runs a skill script as the agent does, with the given {@code gh} directory first on PATH. Git cannot reach the
     * network, as in the sandbox.
     */
    private ProcessResult agentRun(Path dir, Path ghDir, Path runDir, String script, String... args) throws Exception {
        Path tmp = runDir.resolve("work/tmp");
        Files.createDirectories(tmp);
        Map<String, String> env = new HashMap<>();
        env.put("HOME", tempDir.toString());
        env.put("PATH", ghDir + ":/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin");
        env.put("TMPDIR", tmp.toString());
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        env.put("GIT_ALLOW_PROTOCOL", "file");
        env.put("GIT_TERMINAL_PROMPT", "0");
        List<String> command =
                new ArrayList<>(List.of(skillScripts.resolve(script).toString()));
        command.addAll(List.of(args));
        return fixture.runner.run(ProcessSpec.of(command)
                .env(env)
                .cleanEnvironment()
                .in(dir)
                .timeout(Duration.ofSeconds(60))
                .build());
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
        throw new AssertionError("shim.sh template not found");
    }
}
