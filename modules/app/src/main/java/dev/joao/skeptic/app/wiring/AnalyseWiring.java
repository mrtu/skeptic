package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.app.api.jobs.JobHandlers;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.CompileErrorSource;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.jobs.JobEventStream;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.overlay.read.OverlaySurfaces;
import dev.joao.skeptic.workflows.analyse.AnalyseHandler;
import dev.joao.skeptic.workflows.analyse.AnalyseTrigger;
import dev.joao.skeptic.workflows.analyse.IndexReadiness;
import dev.joao.skeptic.workflows.analyse.ReviewContexts;
import dev.joao.skeptic.workflows.analyse.StoredPlans;
import dev.joao.skeptic.workflows.index.IndexScheduler;
import java.time.Clock;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The analyse job (DESIGN §5.1, §6, WF-5) and the facts builder sync runs at its {@code facts} stage (every tier 1
 * provider, DESIGN §6.7).
 *
 * <ul>
 *   <li>{@link StoredPlans}: the app's {@code PlanSource}, read by the {@code plan} and {@code unit} MCP tools and by
 *       {@code /api/prs/{n}/units} (APP-7).
 *   <li>The handler, registered for {@code ANALYSE}. It reads the overlay ({@link OverlayQuery},
 *       {@link OverlaySurfaces}) when a bean gives one, and runs without it otherwise.
 *   <li>The trigger, given to the index scheduler when the index job is on: a sync whose sides are indexed, and an index
 *       that makes the last side of a synced head ready, enqueue its analyse.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class AnalyseWiring {

    @Bean
    FactsBuilder factsBuilder(FindingQuery findings, Clock clock) {
        return FactsBuilder.tier1(findings, clock);
    }

    /** The stored plans, the app's {@code PlanSource}. */
    @Bean
    StoredPlans storedPlans(DataSource dataSource) {
        return StoredPlans.sqlite(dataSource);
    }

    /** The REVIEW job's {@code params.context}, for {@code plan()}'s {@code userContext}. */
    @Bean
    ReviewContexts reviewContexts(ObjectProvider<JobQueue> queue) {
        return new ReviewContexts(id -> queue.getObject().findById(id));
    }

    @Bean
    IndexReadiness indexReadiness(IndexWiring.IndexDatabase database, ObjectProvider<JobQueue> queue) {
        return IndexReadiness.of(database.reads(), queue::getObject);
    }

    @Bean
    AnalyseHandler analyseHandler(
            ObjectProvider<JobQueue> queue,
            PrSnapshots snapshots,
            GitObjects git,
            DiffSource diffs,
            IndexReadiness readiness,
            CodeFacts code,
            CodeIntel intel,
            FindingQuery findings,
            FactsStore facts,
            FactsBuilder factsBuilder,
            ObjectProvider<CompileErrorSource> compileErrors,
            ObjectProvider<OverlayQuery> overlay,
            ObjectProvider<OverlaySurfaces> surfaces,
            IndexWiring.IndexDatabase database,
            DataSource dataSource,
            JobEventStream events,
            Clock clock) {
        IndexStore index = new IndexStore(database.reads());
        return new AnalyseHandler(new AnalyseHandler.Ports(
                id -> queue.getObject().findById(id),
                snapshots,
                git,
                diffs,
                readiness,
                code,
                intel,
                findings,
                facts,
                factsBuilder,
                Optional.ofNullable(compileErrors.getIfAvailable()),
                Optional.ofNullable(overlay.getIfAvailable()),
                Optional.ofNullable(surfaces.getIfAvailable()),
                index::entryPointCheck,
                dataSource,
                events,
                clock));
    }

    @Bean
    JobHandlers.Registration analyseRegistration(AnalyseHandler handler) {
        return new JobHandlers.Registration(JobType.ANALYSE, handler);
    }

    /** The trigger, handed to the index scheduler when the index job is on, so it enqueues analyses from the start. */
    @Bean
    AnalyseTrigger analyseTrigger(
            ObjectProvider<JobQueue> queue,
            PrSnapshots snapshots,
            IndexReadiness readiness,
            DataSource dataSource,
            ObjectProvider<IndexScheduler> scheduler) {
        AnalyseTrigger trigger = new AnalyseTrigger(queue::getObject, snapshots, readiness, dataSource);
        scheduler.ifAvailable(s -> s.analyseWith(trigger));
        return trigger;
    }
}
