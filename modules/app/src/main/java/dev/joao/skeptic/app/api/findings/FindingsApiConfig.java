package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.export.ExportLint;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.findings.export.LinterProbe;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import dev.joao.skeptic.workflows.review.ResumableReviews;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import dev.joao.skeptic.workflows.review.ReviewSources;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The human edits and export behind the workspace (DESIGN §7.8): the pending edits store, the one exporter (its per-PR
 * lock lives in the instance) and the skill's linter. The EXPORT job handler is WF-3's, registered by
 * {@code ExportWiring} with this exporter.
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

    /**
     * Whether the user's {@code review_lint.py} accepts the {@code human pass} entry an export writes (W-1). One per
     * app: the probe caches its answer by the script's hash, so an edited script is probed again.
     */
    @Bean
    LinterProbe linterProbe(ExportLint lint, SkepticProperties skeptic) {
        return FindingsModule.linterProbe(
                lint, skeptic.skillDir().toAbsolutePath().normalize().resolve("scripts/review_lint.py"));
    }

    /** Edits and exports are off unless the probe saw the linter accept a human pass (W-1). */
    @Bean
    HumanPassGate humanPassGate(LinterProbe probe) {
        return () -> gate(probe.humanPass());
    }

    /** Why edits are off for this probe answer, or empty when the linter accepts a human pass. */
    static Optional<String> gate(LinterProbe.HumanPass answer) {
        if (answer.accepted()) {
            return Optional.empty();
        }
        return Optional.of(
                answer.support() == LinterProbe.Support.REJECTED
                        ? HumanPassGate.UNSUPPORTED
                        : "The linter could not be checked for a human pass, so edits are off: " + answer.detail());
    }

    /** The PR's review that can still be resumed, which an export would make conflict (W-3). */
    @Bean
    ResumableReviews resumableReviews(ReviewRuns runs, ObjectProvider<JobQueue> queue) {
        return ResumableReviews.of(runs, ReviewSources.jobs(queue::getObject));
    }

    /** Verdicts keyed by the script's hash too, so a new {@code review_lint.py} lints again (A-4). */
    @Bean
    ReviewFileLint reviewFileLint(Exporter exporter, SkepticProperties skeptic) {
        Path skill = skeptic.skillDir().toAbsolutePath().normalize();
        return new ReviewFileLint(exporter, () -> ReviewFileLint.scriptHash(skill), Files::readAllBytes);
    }
}
