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
import dev.joao.skeptic.findings.export.ReopenProbe;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.reviewfile.lint.ReviewLint;
import dev.joao.skeptic.workflows.review.ResumableReviews;
import dev.joao.skeptic.workflows.review.ReviewRuns;
import dev.joao.skeptic.workflows.review.ReviewSources;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Optional;
import java.util.concurrent.Executor;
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

    /**
     * The pending edits and the agent's proposals (THR-2). A reopen under the finding's own id is accepted only when
     * the shared {@link ReopenProbe} says the user's linter takes a closed id back, else it is offered as a new id.
     */
    @Bean
    PendingEdits pendingEdits(
            DataSource dataSource,
            GitObjects git,
            UlidGenerator ids,
            Clock clock,
            ReopenProbe reopen,
            MigratedSchema m) {
        return FindingsModule.pendingEdits(dataSource, git, ids, clock, reopen);
    }

    /** The skill's {@code review_lint.py}, through {@link ReviewLint}. */
    @Bean
    ExportLint exportLint(SkepticProperties skeptic, ProcessRunner processes) {
        return new ReviewLint(skeptic.skillDir().toAbsolutePath().normalize(), processes)::lint;
    }

    /** The one exporter, which writes a reopen back under its own id only when the shared probe accepts it. */
    @Bean
    Exporter exporter(
            DataSource dataSource,
            PendingEdits edits,
            ExportLint lint,
            Clock clock,
            ReopenProbe reopen,
            MigratedSchema m) {
        return FindingsModule.exporter(dataSource, edits, lint, clock, FindingsModule.promoter(), reopen);
    }

    /**
     * Whether the user's {@code review_lint.py} accepts a closed finding's id coming back (THR-2, finding-threads
     * §3.3), shared by the pending edits, the exporter and the rollbacks, so all three decide alike. Probed in the
     * background like the human pass, once per content of the skill's {@code scripts/}.
     */
    @Bean
    ReopenProbe reopenProbe(ExportLint lint, SkepticProperties skeptic, Clock clock) {
        Executor executor =
                task -> Thread.ofVirtual().name("skeptic-reopen-probe").start(task);
        return FindingsModule.reopenProbe(
                lint, skeptic.skillDir().toAbsolutePath().normalize(), clock, executor);
    }

    /**
     * Whether the user's {@code review_lint.py} accepts the {@code human pass} entry an export writes (W-1). One per
     * app: the probe caches its answer by the hash of the skill's {@code scripts/}, so an edited linter, or a module
     * it imports, is probed again (F13-4).
     */
    @Bean
    LinterProbe linterProbe(ExportLint lint, SkepticProperties skeptic, Clock clock) {
        return probe(lint, skeptic.skillDir().toAbsolutePath().normalize(), clock);
    }

    /**
     * The probe on its own virtual threads (F13-4): {@code GET /api/meta} and the edit requests ask
     * {@link LinterProbe#humanPass()}, which answers at once and never waits for the linter. No {@code Executor} bean,
     * which would replace Spring's own task executor.
     */
    static LinterProbe probe(ExportLint lint, Path skillDir, Clock clock) {
        Executor executor =
                task -> Thread.ofVirtual().name("skeptic-linter-probe").start(task);
        return FindingsModule.linterProbe(lint, skillDir, clock, executor);
    }

    /** Edits and exports are off unless the probe saw the linter accept a human pass (W-1). */
    @Bean
    HumanPassGate humanPassGate(LinterProbe probe) {
        return new HumanPassGate() {
            @Override
            public Optional<String> refusal() {
                return gate(probe.humanPass());
            }

            @Override
            public State state() {
                return FindingsApiConfig.state(probe.humanPass());
            }
        };
    }

    /** The gate's state for one probe answer: unknown while the probe has no verdict (F17-1). */
    static HumanPassGate.State state(LinterProbe.HumanPass answer) {
        return new HumanPassGate.State(gate(answer), answer.support() == LinterProbe.Support.UNKNOWN);
    }

    /**
     * The most of the linter's own words the gate quotes. Every {@code /api/meta} answer carries the gate's text, and
     * a linter can print a lot (FIX-17).
     */
    static final int LINTER_TEXT_MAX = 2_000;

    /** What ends a quote that was cut. */
    static final String CUT = " ... (cut)";

    private static String capped(String text) {
        return text.length() <= LINTER_TEXT_MAX ? text : text.substring(0, LINTER_TEXT_MAX) + CUT;
    }

    /**
     * Why edits are off for this probe answer, or empty when the linter accepts a human pass. A rejection carries
     * the linter's own errors (F13-4), which quote the probe's file and the skill: untrusted text for the UI.
     */
    static Optional<String> gate(LinterProbe.HumanPass answer) {
        if (answer.accepted()) {
            return Optional.empty();
        }
        if (answer.support() == LinterProbe.Support.REJECTED) {
            String why = answer.errors().isEmpty() ? answer.detail() : String.join("; ", answer.errors());
            return Optional.of(HumanPassGate.UNSUPPORTED + ". The linter said: " + capped(why));
        }
        return Optional.of(
                "The linter could not be checked for a human pass, so edits are off: " + capped(answer.detail()));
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
