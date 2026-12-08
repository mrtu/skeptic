package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.export.ExportBeforeReview;
import dev.joao.skeptic.workflows.export.ExportHandler;
import dev.joao.skeptic.workflows.export.ExportSettings;
import dev.joao.skeptic.workflows.review.ResumableReviews;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import dev.joao.skeptic.workflows.review.ReviewSources;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The {@code export} job (DESIGN §5.1, §7.8, WF-3): the {@link ExportHandler} registered for {@link JobType#EXPORT},
 * and {@link ReviewExport}, which puts the export at the start of a review ({@link ExportBeforeReview}) in front of
 * the review's handler. Both use the app's one {@link Exporter}, so its per-PR lock covers the API's exports too.
 *
 * <p>The {@link PendingEdits} and the {@link Exporter} are APP-3's beans ({@code FindingsApiConfig}), the exporter
 * linting with the user's own {@code review_lint.py}. {@code POST /api/prs/{n}/export} enqueues the EXPORT job this
 * class registers.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class ExportWiring {

    static ExportSettings exportSettings(SkepticProperties skeptic) {
        return ExportSettings.humanPass(skeptic.reviewsDir().toAbsolutePath().normalize());
    }

    @Bean
    JobHandlers.Registration exportRegistration(
            SkepticProperties skeptic,
            ObjectProvider<JobQueue> queue,
            Exporter exporter,
            PendingEdits pendingEdits,
            JobEventStream events,
            LinterProbe probe,
            ResumableReviews resumable) {
        ExportHandler handler = new ExportHandler(
                exportSettings(skeptic),
                new ExportHandler.Ports(
                        ReviewSources.jobs(queue::getObject), exporter, pendingEdits, events, probe, resumable));
        log.info("EXPORT jobs registered: review files in {}", skeptic.reviewsDir());
        return new JobHandlers.Registration(JobType.EXPORT, handler);
    }

    /**
     * Puts the export of DESIGN §7.8 step 2 in front of a review handler: {@code ReviewWiring} wraps its handler with
     * {@link #wrap} before registering it, so a review exports the PR's pending edits first under the PR writer lock
     * it already holds.
     */
    public record ReviewExport(ExportSettings settings, ExportBeforeReview.Ports ports) {
        public ExportBeforeReview wrap(JobHandler review) {
            return new ExportBeforeReview(review, settings, ports);
        }
    }

    @Bean
    ReviewExport reviewExport(
            SkepticProperties skeptic,
            ObjectProvider<JobQueue> queue,
            ReviewRuns runs,
            Exporter exporter,
            PendingEdits pendingEdits,
            JobEventStream events,
            LinterProbe probe) {
        return new ReviewExport(
                exportSettings(skeptic),
                new ExportBeforeReview.Ports(
                        ReviewSources.jobs(queue::getObject), runs, exporter, pendingEdits, events, probe));
    }
}
