package dev.joao.skeptic.workflows.export;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.reviewfile.lint.LintResult;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The export at the start of a review (DESIGN §7.8 step 2), in front of a stand-in review handler that records the
 * review file as it found it. {@link ExportReReviewTest} runs it in front of the real one.
 */
class ExportBeforeReviewTest {
    @TempDir
    Path temp;

    private ExportHarness h;
    private final StubContext context = new StubContext();
    private final Review review = new Review();

    /** Records the review file each time it runs, and its job, standing in for the review handler. */
    private final class Review implements JobHandler {
        final List<String> seen = new CopyOnWriteArrayList<>();
        final List<JobId> jobs = new CopyOnWriteArrayList<>();

        @Override
        public void handle(JobId job, String params, JobContext ctx) {
            jobs.add(job);
            seen.add(Files.exists(h.target()) ? h.fileText() : "");
        }

        @Override
        public boolean isDeterministic() {
            return false;
        }

        @Override
        public List<String> stages() {
            return List.of("prepare", "run");
        }

        final List<JobId> abandoned = new CopyOnWriteArrayList<>();

        @Override
        public void abandoned(JobId job) {
            abandoned.add(job);
        }
    }

    @BeforeEach
    void setUp() throws IOException {
        h = new ExportHarness(temp);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private List<String> eventTypes(JobId job) {
        return h.events.types(job);
    }

    @Test
    void pendingEditsAreExportedByTheReviewJobBeforeTheReviewReadsTheFile() throws Exception {
        PendingEdit severity = h.severityOfW1();
        PendingEdit added = h.addSuggestion();
        JobId job = h.reviewJob();

        h.exportBefore(review).handle(job, "{}", context);

        assertThat(review.jobs).containsExactly(job);
        assertThat(review.seen)
                .singleElement()
                .satisfies(text -> assertThat(text)
                        .contains("- human pass @ `96c6d84847`")
                        .contains("##### 101-S1 - Build output is not checked")
                        .contains("- **Severity:** Blocker (changed from Warning on 2026-12-07)"));
        assertThat(review.seen.getFirst()).isEqualTo(h.fileText());
        assertThat(h.state(severity)).isEqualTo("EXPORTED " + job.value());
        assertThat(h.state(added)).isEqualTo("EXPORTED " + job.value());
        assertThat(eventTypes(job)).containsExactly("export-started", "review-log-entry", "export-outcome");
        // The export is part of the review job, not a stage of its own
        assertThat(context.stages()).isEmpty();
    }

    @Test
    void withNoPendingEditTheReviewRunsOnTheFileAsItIs() throws Exception {
        byte[] before = Files.readAllBytes(h.target());
        JobId job = h.reviewJob();

        h.exportBefore(review).handle(job, "{}", context);

        assertThat(review.seen).containsExactly(new String(before, java.nio.charset.StandardCharsets.UTF_8));
        assertThat(h.rules.seen).isEmpty();
        assertThat(eventTypes(job)).isEmpty();
    }

    @Test
    void aReviewStartCompletesAnAttemptLeftStagedWithNothingPending() throws Exception {
        // Wave M3b review, N19-3: otherwise the review merges over a store that never learnt what the file says, and
        // a later export completes the old attempt over the review's values
        JobId crashed = h.attemptLeftStagedWithNothingPending();
        JobId job = h.reviewJob();

        h.exportBefore(review).handle(job, "{}", context);

        assertThat(h.attempt(crashed)).isEqualTo("DONE");
        assertThat(h.severityOfW1InTheStore()).isEqualTo("BLOCKER");
        assertThat(review.jobs).containsExactly(job);
        assertThat(eventTypes(job)).contains("export-outcome");
    }

    @Test
    void aReadOnlyFileIsReviewedWithTheEditsStillPending() throws Exception {
        PendingEdit edit = h.severityOfW1();
        h.lint = (file, pr, version, prev) ->
                LintResult.failed(List.of(LintViolation.of("R030", "no Not verified section")), "R030");
        byte[] before = Files.readAllBytes(h.target());
        JobId job = h.reviewJob();

        h.exportBefore(review).handle(job, "{}", context);

        assertThat(review.seen).containsExactly(new String(before, java.nio.charset.StandardCharsets.UTF_8));
        assertThat(h.state(edit)).isEqualTo("PENDING -");
        assertThat(h.events.events().stream()
                        .filter(e -> e.job().equals(job) && e.type().equals("export-outcome"))
                        .map(e -> e.summary()))
                .singleElement()
                .asString()
                .startsWith("needs-attention: READ_ONLY: ");
    }

    @Test
    void anExportThatFailsTheLintStopsTheReviewBeforeItStarts() throws Exception {
        PendingEdit edit = h.severityOfW1();
        h.lint = (file, pr, version, prev) -> prev.isEmpty()
                ? LintResult.passed("ok")
                : LintResult.failed(List.of(LintViolation.of("R022", "no row for 101-W1")), "R022");
        JobId job = h.reviewJob();

        assertThatThrownBy(() -> h.exportBefore(review).handle(job, "{}", context))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
                    assertThat(e.outcome().reason())
                            .startsWith("EXPORT_LINT_FAILED: the exported file failed the linter")
                            .endsWith("R022: no row for 101-W1");
                });
        assertThat(review.jobs).isEmpty();
        assertThat(h.state(edit)).isEqualTo("PENDING -");
    }

    @Test
    void aConflictStopsTheReviewBeforeItStarts() throws Exception {
        PendingEdit edit = h.severityOfW1();
        String outside = h.fileText() + "\nEdited by hand.\n";
        h.lint = (file, pr, version, prev) -> {
            if (prev.isPresent()) {
                write(h.target(), outside);
            }
            return h.rules.lint(file, pr, version, prev);
        };
        JobId job = h.reviewJob();

        assertThatThrownBy(() -> h.exportBefore(review).handle(job, "{}", context))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.NEEDS_ATTENTION);
                    assertThat(e.outcome().reason()).startsWith("EXPORT_CONFLICT: ");
                });
        assertThat(review.jobs).isEmpty();
        assertThat(h.fileText()).isEqualTo(outside);
        assertThat(h.state(edit)).isEqualTo("PENDING -");
        assertThat(eventTypes(job)).containsExactly("export-started", "export-conflict", "export-outcome");
    }

    @Test
    void aRefusedExportFailsTheReviewBeforeItStarts() throws Exception {
        h.severityOfW1();
        write(h.target(), h.fileText().replace("| PR | [#101]", "| PR | [#102]"));
        JobId job = h.reviewJob();

        assertThatThrownBy(() -> h.exportBefore(review).handle(job, "{}", context))
                .isInstanceOfSatisfying(JobOutcomeException.class, e -> {
                    assertThat(e.outcome().status()).isEqualTo(JobStatus.FAILED);
                    assertThat(e.outcome().reason()).startsWith("EXPORT_REFUSED: ");
                });
        assertThat(review.jobs).isEmpty();
    }

    @Test
    void aFirstReviewWithAddedFindingsAndNoFileRunsAndSaysWhy() throws Exception {
        PendingEdit added = h.addSuggestion();
        Files.delete(h.target());
        JobId job = h.reviewJob();

        h.exportBefore(review).handle(job, "{}", context);

        assertThat(review.jobs).containsExactly(job);
        assertThat(h.state(added)).isEqualTo("PENDING -");
        assertThat(h.events.events().stream().filter(e -> e.job().equals(job)).map(e -> e.type() + " " + e.summary()))
                .containsExactly(
                        "export-skipped 1 pending edit(s) and no review file yet: the review's plan carries them");
    }

    @Test
    void anAmbiguousReviewFileIsLeftToTheReviewToReport() throws Exception {
        h.severityOfW1();
        Files.copy(h.target(), h.reviewsDir.resolve("OTHER-1_pr_101_review.md"));
        JobId job = h.reviewJob();

        h.exportBefore(review).handle(job, "{}", context);

        assertThat(review.jobs).containsExactly(job);
        assertThat(eventTypes(job)).containsExactly("export-skipped");
        assertThat(h.rules.seen).isEmpty();
    }

    @Test
    void aCancelledReviewOrOneWithoutAPrIsHandedOnWithoutAnExport() throws Exception {
        PendingEdit edit = h.severityOfW1();
        JobId noPr = h.job(JobType.REVIEW, OptionalInt.empty(), "{}");
        JobId unknown = JobId.of(h.ids.next());

        h.exportBefore(review).handle(noPr, "{}", context);
        h.exportBefore(review).handle(unknown, "{}", context);
        context.cancel();
        JobId cancelled = h.reviewJob();
        h.exportBefore(review).handle(cancelled, "{}", context);

        assertThat(review.jobs).containsExactly(noPr, unknown, cancelled);
        assertThat(h.state(edit)).isEqualTo("PENDING -");
        assertThat(h.rules.seen).isEmpty();
    }

    @Test
    void theWrapperIsTheReviewToTheQueue() {
        ExportBeforeReview wrapper = h.exportBefore(review);

        assertThat(wrapper.isDeterministic()).isFalse();
        assertThat(wrapper.stages()).containsExactly("prepare", "run");
        assertThat(wrapper.review()).isSameAs(review);
        JobId job = h.reviewJob();
        wrapper.abandoned(job);
        assertThat(review.abandoned).containsExactly(job);
    }

    private static void write(Path p, String text) {
        try {
            Files.writeString(p, text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
