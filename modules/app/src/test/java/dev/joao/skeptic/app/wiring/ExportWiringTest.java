package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobEvent;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobPriority;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.workflows.export.ExportBeforeReview;
import dev.joao.skeptic.workflows.export.ExportHandler;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The real wiring registers the {@code export} job with the app's one exporter, and an EXPORT job enqueued on the
 * queue writes a pending edit into the review file in {@code skeptic.review.reviews-dir} (linted by the stub skill of
 * {@code fixtures/workflows/skill}).
 */
@SpringBootTest
@ActiveProfiles("test")
class ExportWiringTest {
    private static final PrNumber PR = PrNumber.of(101);
    private static final Path ROOT = tempDir();
    private static final Path REPO_ROOT = repoRoot();
    private static final Set<String> ENDINGS =
            Set.of("succeeded", "failed", "needs-attention", "aborted", "cancelled", "interrupted");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add(
                "skeptic.review.reviews-dir", () -> ROOT.resolve("pr-analysis").toString());
        registry.add(
                "skeptic.skill-dir",
                () -> REPO_ROOT.resolve("fixtures/workflows/skill").toString());
    }

    @Autowired
    ApplicationContext context;

    @Autowired
    JobHandlers handlers;

    @Autowired
    JobQueue queue;

    @Autowired
    JobEventStream events;

    @Autowired
    PendingEdits edits;

    @Autowired
    Exporter exporter;

    @Autowired
    FindingQuery findings;

    @Autowired
    DataSource dataSource;

    @Autowired
    UlidGenerator ids;

    @Autowired
    ExportWiring.ReviewExport reviewExport;

    @Test
    void exportIsRegisteredWithTheOneExporterAndPendingEdits() {
        assertThat(handlers.handler(JobType.EXPORT)).containsInstanceOf(ExportHandler.class);
        assertThat(handlers.stages(JobType.EXPORT)).containsExactly(ExportHandler.STAGE);
        assertThat(context.getBeanNamesForType(Exporter.class)).hasSize(1);
        assertThat(context.getBeanNamesForType(PendingEdits.class)).hasSize(1);
    }

    @Test
    void theReviewExportPutsTheExportInFrontOfAReviewHandlerWithTheSameExporter() {
        JobHandler review = new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) {}

            @Override
            public boolean isDeterministic() {
                return false;
            }
        };

        ExportBeforeReview wrapped = reviewExport.wrap(review);

        assertThat(wrapped.review()).isSameAs(review);
        assertThat(reviewExport.ports().exporter()).isSameAs(exporter);
        assertThat(reviewExport.ports().edits()).isSameAs(edits);
        assertThat(reviewExport.settings().reviewsDir()).isEqualTo(ROOT.resolve("pr-analysis"));
    }

    @Test
    void anExportJobWritesThePendingEditsIntoTheReviewFile() throws Exception {
        Path file = Files.createDirectories(ROOT.resolve("pr-analysis")).resolve("NO-ISSUE_pr_101_review.md");
        Files.copy(REPO_ROOT.resolve("fixtures/fake-claude/scenarios/success/review.md"), file);
        var view = ReviewFileParser.create().parse(file).file().orElseThrow().buildView();
        FindingsModule.merger(dataSource, ids).mergeAndPersist(PR, view, JobId.of(ids.next()));
        FindingView w1 = findings.findings(PR).stream()
                .filter(f -> f.fileId().map(FindingFileId::toString).orElse("").equals("101-W1"))
                .findFirst()
                .orElseThrow();
        assertThat(edits.changeSeverity(w1.key(), Severity.BLOCKER, "joao")).isInstanceOf(EditOutcome.Recorded.class);

        Map<String, CountDownLatch> ended = new ConcurrentHashMap<>();
        Job job;
        JobEventStream.Subscription subscription = events.subscribe(e -> endedLatch(ended, e));
        try {
            job = queue.enqueue(
                    new EnqueueRequest(JobType.EXPORT, OptionalInt.of(PR.value()), "", "{}", JobPriority.USER));
            assertThat(ended.computeIfAbsent(job.id().value(), k -> new CountDownLatch(1))
                            .await(30, TimeUnit.SECONDS))
                    .isTrue();
        } finally {
            subscription.close();
        }

        Job done = queue.findById(job.id()).orElseThrow();
        assertThat(done.status()).as(done.error().orElse("")).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(Files.readString(file))
                .contains("- human pass @ `96c6d84847`")
                .contains("- **Severity:** Blocker (changed from Warning on ");
        assertThat(edits.pending(PR)).isEmpty();
        assertThat(queue.stages(job.id()))
                .singleElement()
                .satisfies(s -> assertThat(s.stage()).isEqualTo(ExportHandler.STAGE));
    }

    private static void endedLatch(Map<String, CountDownLatch> ended, JobEvent event) {
        if (ENDINGS.contains(event.type())) {
            ended.computeIfAbsent(event.job().value(), k -> new CountDownLatch(1))
                    .countDown();
        }
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("skeptic-export-wiring").toRealPath();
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
