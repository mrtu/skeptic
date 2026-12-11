package dev.joao.skeptic.workflows.ask;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The {@code context/} files an ask prepares for the fixture's finding {@code 101-W1} (THR-4), against goldens in
 * {@code fixtures/workflows/ask}: at the head the finding was raised at, and a stale review, the job pinned to a newer
 * head ({@code pr101.rereview}) than the one the finding's anchors were recorded at, so they are carried to it. The
 * review file is a byte copy. Run with {@code -Dskeptic.update-goldens=true} to write the goldens again.
 */
class AskContextGoldenTest {
    private static final List<String> FILES = List.of("finding.md", "code.md", "thread.md");

    @TempDir
    Path temp;

    private AskHarness h;
    private FindingKey finding;

    @BeforeEach
    void setUp() throws Exception {
        h = new AskHarness(temp);
        finding = h.reviewed();
        h.clock.advance(Duration.ofMinutes(5));
        h.userMessage(finding, "Isn't `set -e` too blunt here?", Optional.empty());
        h.clock.advance(Duration.ofMinutes(1));
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private Path context(Optional<CommitSha> pinned) throws Exception {
        String message = h.thread(finding).getLast().id();
        h.scenario("ask-reply");
        JobId job = h.job(pinned, new AskParams(finding, message).toJson());
        AskOutcome outcome = h.handler().ask(job, h.jobs.get(job).params(), new TestAskContext());
        assertThat(outcome.status()).as(outcome.describe()).isEqualTo(JobStatus.SUCCEEDED);
        return h.runDir(job).resolve("work/context");
    }

    @Test
    void theContextAtTheFindingsOwnHeadMatchesTheGoldens() throws Exception {
        Path context = context(Optional.of(AskHarness.HEAD));

        matches(context, "at-head");
        assertThat(context.resolve("review.md")).hasSameBinaryContentAs(h.reviewsDir.resolve(AskHarness.REVIEW_NAME));
    }

    @Test
    void aStaleReviewCarriesTheAnchorsToThePinnedHead() throws Exception {
        newerHeadSynced();

        Path context = context(Optional.of(AskHarness.REREVIEW));

        matches(context, "stale");
        String findingMd = Files.readString(context.resolve("finding.md"));
        assertThat(findingMd)
                .contains("at " + AskHarness.REREVIEW.hex())
                .contains("from scripts/build.sh:3 at " + AskHarness.HEAD.hex());
        assertThat(Files.readString(context.resolve("code.md"))).contains("echo \"Building...\"");
    }

    @Test
    void aJobWithoutAHeadPinsTheLatestSyncedOne() throws Exception {
        newerHeadSynced();

        Path context = context(Optional.empty());

        matches(context, "stale");
    }

    /** A sync of the newer head, a minute later, so it is the PR's latest snapshot. */
    private void newerHeadSynced() {
        h.clock.advance(Duration.ofMinutes(1));
        h.synced(AskHarness.REREVIEW);
    }

    private static void matches(Path context, String name) throws Exception {
        Path goldens = AskHarness.repoRoot().resolve("fixtures/workflows/ask").resolve(name);
        boolean update = Boolean.getBoolean("skeptic.update-goldens");
        List<String> written = new java.util.ArrayList<>();
        for (String file : FILES) {
            Path golden = goldens.resolve(file);
            if (update || !Files.exists(golden)) {
                Files.createDirectories(goldens);
                Files.writeString(golden, Files.readString(context.resolve(file), StandardCharsets.UTF_8));
                written.add(golden.toString());
            }
        }
        assertThat(written).as("goldens written: check them").isEmpty();
        for (String file : FILES) {
            assertThat(Files.readString(context.resolve(file), StandardCharsets.UTF_8))
                    .as(file)
                    .isEqualTo(Files.readString(goldens.resolve(file), StandardCharsets.UTF_8));
        }
    }
}
