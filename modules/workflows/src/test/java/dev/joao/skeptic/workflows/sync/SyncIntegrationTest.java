package dev.joao.skeptic.workflows.sync;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.replay.ReplayRecord;
import dev.joao.skeptic.ai.replay.ReplayRecords;
import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.git.MainClone;
import dev.joao.skeptic.store.ModuleSchema;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import dev.joao.skeptic.workflows.internal.snapshot.SqlitePrSnapshots;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Full integration test for sync workflow: creates a real repo, runs the sync handler with the
 * user's real skill scripts and a fake gh, verifies the snapshot, replay records, facts pack, and
 * that replay produces identical output.
 *
 * <p>Tagged "skill" because it needs ~/.claude-optz/skills/code-review/scripts/pr_context.sh.
 */
@Tag("skill")
final class SyncIntegrationTest {

    @TempDir
    Path tempDir;

    private final ProcessRunner processRunner = ProcessRunners.jdk();

    private TestDatabase db;

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    @Test
    void fullSyncWorkflow() throws Exception {
        // Find the real skill scripts
        String skillDir = System.getenv("SKEPTIC_SKILL_DIR");
        if (skillDir == null || skillDir.isBlank()) {
            skillDir = System.getProperty("user.home") + "/.claude-optz/skills/code-review";
        }

        Path prContextScript = Path.of(skillDir, "scripts/pr_context.sh");
        if (!Files.exists(prContextScript)) {
            throw new AssertionError("pr_context.sh not found at: " + prContextScript
                    + ". This test requires the user's skill scripts.");
        }

        Path skillScriptsDir = Path.of(skillDir, "scripts");

        // Create a bare origin and a main clone using the fixture repo
        Path originPath = tempDir.resolve("origin.git");
        Path mainClonePath = tempDir.resolve("main");

        createFixtureRepo(originPath, mainClonePath);

        // Create a fake gh that serves fixtures/gh/pr101
        Path fixturesDir = findFixtures();
        Path pr101Fixtures = fixturesDir.resolve("gh/pr101");
        assertThat(pr101Fixtures).exists();

        Path ghInvocationLog = tempDir.resolve("gh-calls.txt");
        Path fakeGh = createFakeGh(pr101Fixtures, ghInvocationLog);

        // Set up the sync handler and job queue
        db = TestDatabase.create(new ModuleSchema("store", 1), WorkflowsModule.SCHEMA);
        MutableClock clock = new MutableClock();
        UlidGenerator ulidGen = new UlidGenerator(clock, new Random(42));

        GitModule gitModule = new GitModule(processRunner);
        String githubUrl = "https://github.com/netspringio/netspring";
        GitObjects gitObjects = gitModule.objects(mainClonePath);
        DiffSource diffSource = gitModule.diffs(mainClonePath);
        MainClone mainClone = gitModule.mainClone(mainClonePath, githubUrl);

        PrSnapshots prSnapshots = new SqlitePrSnapshots(db.dataSource());

        FactsBuilder factsBuilder = new FactsBuilder(List.of(), clock);
        InMemoryFactsStore factsStore = new InMemoryFactsStore();

        Path javaHome = Path.of(System.getProperty("java.home"));
        Path javaExec = javaHome.resolve("bin/java");
        String classpath = System.getProperty("java.class.path");

        SyncSettings settings = new SyncSettings(
                fakeGh,
                Optional.empty(),
                skillScriptsDir,
                githubUrl,
                mainClonePath,
                tempDir.resolve("runs"),
                javaExec,
                classpath,
                TestRecorderMain.class.getName());

        SyncHandler handler = new SyncHandler(
                mainClone,
                gitObjects,
                diffSource,
                prSnapshots,
                factsBuilder,
                factsStore,
                processRunner,
                settings,
                clock);

        String params = SyncParams.serialise(new SyncParams(PrNumber.of(101), null, null, "master", List.of()));
        JobId jobId = JobId.of(ulidGen.next());
        TestJobContext context = new TestJobContext();
        handler.handle(jobId, params, context);
        assertThat(context.stages().keySet()).containsExactlyElementsOf(handler.stages());

        // Verify: the PR snapshot exists and was saved
        Optional<PrSnapshot> snapshot = prSnapshots.latest(PrNumber.of(101));
        assertThat(snapshot).isPresent();

        PrSnapshot pr = snapshot.get();
        assertThat(pr.pr()).isEqualTo(PrNumber.of(101));
        assertThat(pr.head()).isNotNull();
        assertThat(pr.baseTip()).isNotNull();
        assertThat(pr.mergeBase()).isNotNull();

        // Verify: the replay JSONL exists and is non-empty with no refusals
        Path replayDir = tempDir.resolve("runs").resolve(jobId.value()).resolve("control/replay");
        Path ghJsonl = replayDir.resolve("gh.jsonl");
        assertThat(ghJsonl).exists();

        List<ReplayRecord> records = ReplayRecords.read(ghJsonl);
        assertThat(records).isNotEmpty();
        assertThat(records.stream().filter(ReplayRecord::isRefused))
                .as("No write calls should have been attempted")
                .isEmpty();

        // Verify: the fake gh was called
        assertThat(ghInvocationLog).exists();
        String calls = Files.readString(ghInvocationLog);
        assertThat(calls).isNotBlank();

        // Verify: the facts pack exists
        Optional<FactsPack> factsPack = factsStore.at(pr.pr(), pr.head());
        assertThat(factsPack).isPresent();
        assertThat(factsPack.get().facts()).isNotNull();

        // Verify: the recorders are gone, so a review run cannot reach the real gh through them
        Path runDir = tempDir.resolve("runs").resolve(jobId.value());
        assertThat(runDir.resolve("sync")).doesNotExist();

        // Install AI-1's replay shim where the run directory builder puts it (control/bin/gh)
        Path controlBin = runDir.resolve("control/bin");
        Files.createDirectories(controlBin);
        Path shimGh = controlBin.resolve("gh");
        Files.writeString(shimGh, Files.readString(findShimTemplate()).replace("{{CLI}}", "gh"));
        Files.setPosixFilePermissions(shimGh, PosixFilePermissions.fromString("rwxr-xr-x"));

        Path jobClone = runDir.resolve("repo");
        assertThat(jobClone).exists();

        // The markdown the agent would have seen, straight from the fake gh
        ProcessResult expected = runPrContextMarkdown(prContextScript, jobClone, fakeGh.getParent(), runDir);
        assertThat(expected.exitCode()).as(expected.stderrText()).isZero();

        // Delete the fake gh so only the shim can answer
        Files.delete(fakeGh);
        ProcessResult replayed = runPrContextMarkdown(prContextScript, jobClone, controlBin, runDir);

        assertThat(replayed.exitCode())
                .as("Replay should succeed. stderr: %s", replayed.stderrText())
                .isZero();
        assertThat(replayed.stdoutText()).contains("101").isEqualTo(expected.stdoutText());
        assertThat(runDir.resolve("work/tmp/replay-misses.jsonl")).doesNotExist();
    }

    private void createFixtureRepo(Path originPath, Path mainClonePath) throws Exception {
        // Build the fixture repo using the make-repo.sh script
        Path makeRepoScript = findFixtures().resolve("git/make-repo.sh");
        assertThat(makeRepoScript).exists();

        ProcessResult result =
                processRunner.run(ProcessSpec.of("bash", makeRepoScript.toString(), originPath.toString())
                        .timeout(Duration.ofSeconds(30))
                        .build());

        assertThat(result.exitCode())
                .as("make-repo.sh failed: %s", result.stderrText())
                .isEqualTo(0);

        // Clone it to create the main clone
        result = processRunner.run(ProcessSpec.of("git", "clone", "-q", originPath.toString(), mainClonePath.toString())
                .timeout(Duration.ofSeconds(10))
                .build());

        assertThat(result.exitCode())
                .as("git clone failed: %s", result.stderrText())
                .isEqualTo(0);
    }

    private Path createFakeGh(Path pr101Fixtures, Path invocationLog) throws Exception {
        Path fakeGh = tempDir.resolve("real/gh");
        Files.createDirectories(fakeGh.getParent());

        String script = String.format("""
                #!/bin/sh
                # Fake gh serving the pr101 payloads
                echo "Called: $*" >> "%s"
                F="%s"
                case "$1 $2" in
                  "auth status") echo "Logged in to github.com"; exit 0 ;;
                  "pr view")
                    # Find the PR number
                    pr=""
                    for arg in "$@"; do
                      case "$arg" in [0-9]*) pr="$arg"; break ;; esac
                    done
                    if [ -f "$F/pr.json" ]; then cat "$F/pr.json"; else echo "{}"; fi
                    exit 0 ;;
                  "pr list")
                    dir=""; br=""
                    while [ $# -gt 0 ]; do
                      case "$1" in --base|--head) dir="${1#--}"; br="$2"; shift ;; esac
                      shift
                    done
                    name="prs_${dir}_$(printf '%%s' "$br" | tr '/:' '__')"
                    if [ -f "$F/$name.json" ]; then cat "$F/$name.json"; else echo '[]'; fi
                    exit 0 ;;
                  "api graphql")
                    echo '{"data":{"repository":{"pullRequest":{"reviewThreads":'\
                '{"nodes":[],"pageInfo":{"hasNextPage":false,"endCursor":null}}}}}}'
                    exit 0 ;;
                esac
                echo "fake-gh: unhandled: $*" >&2
                exit 1
                """, invocationLog, pr101Fixtures);

        Files.writeString(fakeGh, script);
        Files.setPosixFilePermissions(fakeGh, PosixFilePermissions.fromString("rwxr-xr-x"));

        return fakeGh;
    }

    private ProcessResult runPrContextMarkdown(Path script, Path clone, Path ghDir, Path runDir) throws Exception {
        Path tmp = runDir.resolve("work/tmp");
        Files.createDirectories(tmp);
        Map<String, String> env = new HashMap<>(System.getenv());
        env.put("PATH", ghDir + ":" + env.get("PATH"));
        env.put("TMPDIR", tmp.toString());
        env.put("GIT_CONFIG_GLOBAL", "/dev/null");
        return processRunner.run(ProcessSpec.of(script.toString(), "101", "--no-fetch", "--markdown")
                .env(env)
                .in(clone)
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

    private static Path findFixtures() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("fixtures");
            if (Files.exists(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not find fixtures directory");
    }
}
