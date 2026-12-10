package dev.joao.skeptic.workflows.export;

import static dev.joao.skeptic.workflows.export.ExportHarness.PR;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.workflows.review.ReviewHandler;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The export and a re-review on the fixture repository, with the real review handler and fake-claude's
 * {@code success} scenario: the review reads the exported file as {@code previous.md}, whether the export ran as its
 * own job before (a manual re-review) or at the start of the review job.
 */
class ExportReReviewTest {
    @TempDir
    Path temp;

    private ExportHarness h;

    @BeforeEach
    void setUp() throws IOException {
        h = new ExportHarness(temp);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    @Test
    void aReviewAfterAnExportJobSeesTheExportedFileAsPrevious() throws Exception {
        PendingEdit severity = h.severityOfW1();
        PendingEdit added = h.addSuggestion();
        JobId export = h.exportJob();
        h.handler().handle(export, "{}", new StubContext());
        byte[] exported = Files.readAllBytes(h.target());
        assertThat(new String(exported, java.nio.charset.StandardCharsets.UTF_8))
                .contains("- human pass @ `96c6d84847`", "##### 101-S1 - Build output is not checked");
        assertThat(h.state(severity)).isEqualTo("EXPORTED " + export.value());
        assertThat(h.state(added)).isEqualTo("EXPORTED " + export.value());

        JobId review = h.reviewJob();
        h.reviewHandler().handle(review, "{}", new StubContext());

        assertThat(h.previousOf(review)).hasBinaryContent(exported);
        assertThat(h.runBase.resolve(review.value()).resolve("control/previous.md"))
                .hasBinaryContent(exported);
        assertThat(h.reviewRuns().find(review).orElseThrow().status()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void aReviewWithPendingEditsExportsFirstAndReadsTheExportedFileAsPrevious() throws Exception {
        PendingEdit severity = h.severityOfW1();
        PendingEdit added = h.addSuggestion();
        JobId review = h.reviewJob();
        ReviewHandler handler = h.reviewHandler();

        h.exportBefore(handler).handle(review, "{}", new StubContext());

        String previous = Files.readString(h.previousOf(review));
        assertThat(previous)
                .contains("### 2026-12-07 - human pass @ `96c6d84847` (skill 2026-09-09) - Approve")
                .contains("| 101-W1 | Open | Severity changed from Warning to Blocker: Changed by the reviewer |")
                .contains("##### 101-S1 - Build output is not checked");
        assertThat(DocumentedRulesLint.check(previous, PR)).isEmpty();
        assertThat(h.state(severity)).isEqualTo("EXPORTED " + review.value());
        assertThat(h.state(added)).isEqualTo("EXPORTED " + review.value());
        ReviewRuns.ReviewRun run = h.reviewRuns().find(review).orElseThrow();
        assertThat(run.status()).isEqualTo(JobStatus.SUCCEEDED);
        // The export's events come before the review's first
        List<String> types = h.events.types(review);
        assertThat(types.subList(0, 3)).containsExactly("export-started", "review-log-entry", "export-outcome");
        assertThat(types).contains("review-outcome");
        // FIX-27: both entries the job wrote, the export's human pass then the review's own, in that order (UX3-4)
        assertThat(h.events.events().stream()
                        .filter(e -> e.job().equals(review) && e.type().equals("review-log-entry"))
                        .map(e -> e.summary().replaceAll("^\\S+ (.+) @ \\S+, entry (\\d+) of the log$", "$1 $2")))
                .as("the fake agent writes a new file of one entry, so its entry is the first")
                .containsExactly("human pass 2", "initial review 1");
    }

    @Test
    void aResumedReviewDoesNotExportUnderTheSessionThatReadItsPrevious() throws Exception {
        JobId review = h.reviewJob();
        h.exportBefore(h.reviewHandler()).handle(review, "{}", new StubContext());
        assertThat(h.reviewRuns().find(review)).isPresent();
        PendingEdit later = h.severityOfW1();
        byte[] before = Files.readAllBytes(h.target());
        AtomicInteger handed = new AtomicInteger();
        JobHandler resumed = new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {
                handed.incrementAndGet();
            }

            @Override
            public boolean isDeterministic() {
                return false;
            }
        };

        // The queue hands the same job to the handler again, as JobQueue.resume does
        h.exportBefore(resumed).handle(review, "{}", new StubContext());

        assertThat(handed.get()).isEqualTo(1);
        assertThat(h.state(later)).isEqualTo("PENDING -");
        assertThat(h.target()).hasBinaryContent(before);
    }
}
