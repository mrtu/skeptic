package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The human edits and export behind the workspace (DESIGN §7.8): the pending edits store, the one exporter (its per-PR
 * lock lives in the instance), the skill's linter, and the EXPORT job handler.
 */
@Configuration(proxyBeanMethods = false)
public class FindingsApiConfig {

    @Bean
    PendingEdits pendingEdits(DataSource dataSource, GitObjects git, UlidGenerator ids, Clock clock, MigratedSchema m) {
        return FindingsModule.pendingEdits(dataSource, git, ids, clock);
    }

    /** The skill's {@code review_lint.py}, through {@link ReviewLint}. */
    @Bean
    ExportLint exportLint(SkepticProperties skeptic, ProcessRunner processes) {
        return new ReviewLint(skeptic.skillDir().toAbsolutePath().normalize(), processes)::lint;
    }

    @Bean
    Exporter exporter(DataSource dataSource, PendingEdits edits, ExportLint lint, Clock clock, MigratedSchema m) {
        return FindingsModule.exporter(dataSource, edits, lint, clock);
    }

    @Bean
    ReviewFileLint reviewFileLint(Exporter exporter) {
        return new ReviewFileLint(exporter);
    }

    @Bean
    JobHandlers.Registration exportRegistration(
            Exporter exporter, WorkspaceReviewFiles reviewFiles, ObjectProvider<JobQueue> queue) {
        return new JobHandlers.Registration(
                JobType.EXPORT, new ExportJobHandler(exporter, reviewFiles, () -> queue.getObject()));
    }
}
