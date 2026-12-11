package dev.joao.skeptic.workflows.export;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * An export is its job's in the findings' history (THR-1's request, done in THR-4): the export job's, the review's that
 * exports first, and a recovery's, never Skeptic's {@code SYSTEM}.
 */
class ExportActorsTest {
    @TempDir
    Path temp;

    private ExportHarness h;
    private final StubContext context = new StubContext();

    @BeforeEach
    void setUp() throws Exception {
        h = new ExportHarness(temp);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private List<FindingEvent> exported() {
        return FindingsModule.events(h.db.dataSource(), h.ids).of(h.key("101-W1"), Optional.empty(), 100).stream()
                .filter(e -> e.operation() == EventOperation.EXPORTED)
                .toList();
    }

    @Test
    void anExportJobsExportIsMadeByTheExportJob() throws Exception {
        h.severityOfW1();
        JobId job = h.exportJob();

        h.handler().handle(job, "{}", context);

        assertThat(exported())
                .singleElement()
                .satisfies(e -> assertThat(e.actor()).isEqualTo(Actor.exportJob(job)));
    }

    @Test
    void theExportBeforeAReviewIsMadeByTheReviewJob() throws Exception {
        h.severityOfW1();
        JobId job = h.reviewJob();
        JobHandler review = new JobHandler() {
            @Override
            public void handle(JobId id, String params, JobContext context) {}

            @Override
            public boolean isDeterministic() {
                return false;
            }
        };

        h.exportBefore(review).handle(job, "{}", context);

        assertThat(exported())
                .singleElement()
                .satisfies(e -> assertThat(e.actor()).isEqualTo(Actor.reviewJob(job)));
    }

    @Test
    void aRecoveredExportIsMadeByTheJobThatCompletedIt() throws Exception {
        h.attemptLeftStagedWithNothingPending();
        JobId job = h.exportJob();

        h.handler().handle(job, "{}", context);

        assertThat(exported())
                .isNotEmpty()
                .allSatisfy(e -> assertThat(e.actor().kind()).isEqualTo(Actor.Kind.EXPORT_JOB));
    }
}
