package dev.joao.skeptic.workflows.sync;

import static dev.joao.skeptic.workflows.sync.SyncFixture.shellQuote;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * W1: the skill scripts run outside the sandbox, so sync must never run them in a tree holding PR content. A PR that
 * plants {@code json.py} and {@code sitecustomize.py} at its root must not get them imported by a script's
 * {@code python3 -} heredoc, as {@code pr_context.sh} renders its markdown.
 */
final class SyncSandboxTest {

    private static final JobId JOB = JobId.of("01JDSYNC0000000000000000W1");

    @TempDir
    Path tempDir;

    @Test
    void plantedPythonModulesNeverRunDuringSync() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        Path marker = tempDir.resolve("pwned");
        CommitSha hostileHead = fixture.plantHostileHead(marker);
        Path observed = tempDir.resolve("observed");
        // Like pr_context.sh: cd to the checkout root, then render with a python3 heredoc that imports json
        fixture.script("pr_context.sh", """
                #!/bin/sh
                cd "$(git rev-parse --show-toplevel)"
                ls -A >> %1$s
                env > %1$s.env
                python3 - "$@" <<'PYEOF'
                import json, sys
                PYEOF
                cat <<'EOF'
                %2$s
                EOF
                """.formatted(
                        shellQuote(observed.toString()), SyncFixture.snapshotJson(101, "master")));
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        SyncHandler handler = fixture.handler(
                fixture.settings(fixture.fakeGh(), Optional.empty(), Optional.empty()),
                snapshots,
                new FactsBuilder(List.of(), new MutableClock()),
                new InMemoryFactsStore());

        handler.handle(JOB, params(), new TestJobContext());

        assertThat(snapshots.at(SyncFixture.pr(101), hostileHead))
                .as("the sync succeeded")
                .isPresent();
        assertThat(marker).as("a planted module ran during sync").doesNotExist();
        // The scripts ran (twice) in a tree holding nothing but .git
        assertThat(Files.readAllLines(observed)).containsExactly(".git", ".git");
        assertThat(Files.readString(Path.of(observed + ".env"))).contains("PYTHONSAFEPATH=1\n");
        Path repo = fixture.runDir(JOB).resolve("repo");
        try (Stream<Path> entries = Files.list(repo)) {
            assertThat(entries.map(p -> p.getFileName().toString())).containsExactly(".git");
        }

        // The fixture is armed: the same python3 in a checkout of the hostile head runs the planted module
        Path checkout = tempDir.resolve("checkout");
        fixture.exec(tempDir, "git", "clone", "-q", fixture.origin.toString(), checkout.toString());
        fixture.exec(checkout, "git", "checkout", "-q", hostileHead.hex());
        ProcessResult armed = fixture.runner.run(ProcessSpec.of("python3", "-")
                .in(checkout)
                .env(Map.of("PATH", "/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin"))
                .cleanEnvironment()
                .stdin("import json\n".getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .timeout(Duration.ofSeconds(30))
                .build());
        assertThat(armed.exitCode()).as(armed.stderrText()).isZero();
        assertThat(marker).content().contains("json");
    }

    @Test
    void theRecordingCloneHoldsThePinnedRefsAndNoWorkingTree() throws Exception {
        SyncFixture fixture = SyncFixture.create(tempDir);
        fixture.script("pr_context.sh", "#!/bin/sh\ncat <<'EOF'\n" + SyncFixture.snapshotJson(101, "master") + "EOF\n");
        SyncHandler handler = fixture.handler(
                fixture.settings(fixture.fakeGh(), Optional.empty(), Optional.empty()),
                new InMemoryPrSnapshots(),
                new FactsBuilder(List.of(), new MutableClock()),
                new InMemoryFactsStore());

        handler.handle(JOB, params(), new TestJobContext());

        Path repo = fixture.runDir(JOB).resolve("repo");
        assertThat(fixture.exec(repo, "git", "rev-parse", "refs/review/101").strip())
                .isEqualTo(fixture.sha("pr101.head").hex());
        assertThat(fixture.exec(repo, "git", "rev-parse", "refs/remotes/origin/master")
                        .strip())
                .isEqualTo(fixture.sha("master").hex());
        assertThat(fixture.exec(repo, "git", "remote", "get-url", "origin").strip())
                .isEqualTo(SyncFixture.GITHUB_URL);
        assertThat(fixture.exec(repo, "git", "config", "core.hooksPath").strip())
                .isEqualTo("/dev/null");
        try (Stream<Path> entries = Files.list(repo)) {
            assertThat(entries.map(p -> p.getFileName().toString())).containsExactly(".git");
        }
    }

    private static String params() {
        return SyncParams.serialise(new SyncParams(SyncFixture.pr(101), null, null, "master", List.of()));
    }
}
