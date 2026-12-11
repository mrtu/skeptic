package dev.joao.skeptic.workflows.analyse;

import dev.joao.skeptic.analyse.changes.ChangeAnalyser;
import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.changes.ChangedFile;
import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.analyse.impact.ImpactAnalyser;
import dev.joao.skeptic.analyse.impact.ImpactReport;
import dev.joao.skeptic.analyse.plan.PlanBuilder;
import dev.joao.skeptic.analyse.plan.PlanFacts;
import dev.joao.skeptic.analyse.plan.PlanInput;
import dev.joao.skeptic.analyse.plan.PlanReport;
import dev.joao.skeptic.analyse.plan.PlannedUnit;
import dev.joao.skeptic.analyse.signals.SignalReport;
import dev.joao.skeptic.analyse.signals.SignalRunner;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.CompileErrorSource;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactProvider;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.job.JobEvents;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.index.entry.EntryPointCheck;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.jobs.JobOutcome;
import dev.joao.skeptic.jobs.JobOutcomeException;
import dev.joao.skeptic.overlay.read.OverlaySurface;
import dev.joao.skeptic.overlay.read.OverlaySurfaces;
import dev.joao.skeptic.workflows.internal.analyse.AnalyseJson;
import dev.joao.skeptic.workflows.internal.analyse.AnalyseStages;
import dev.joao.skeptic.workflows.internal.analyse.CrossCheckFacts;
import dev.joao.skeptic.workflows.review.JobLookup;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;

/**
 * The {@code analyse} job (DESIGN §5.1, §6, WF-5): deterministic, for one PR head, once its merge-base and head are
 * indexed. Stages, each keyed by (PR, head, stage) in {@code analyse_stage} and skipped when complete, so a restart
 * runs only the first incomplete stage on, and a second analyse of the same head does nothing:
 *
 * <ol>
 *   <li>{@code changes}: ANA-1's change set of the PR's three-dot diff.
 *   <li>{@code impact}: callers, entry points, tests, callees, graph diff, overlay notes per changed symbol.
 *   <li>{@code signals}: ANA-3's signals.
 *   <li>{@code plan}: units in risk order with their bundles, and the stories, stored in {@link StoredPlans}.
 *   <li>{@code facts}: {@code facts.json} rebuilt with the tier 1 to 4 providers, the GraphQL schema check and the
 *       overlay surface check.
 * </ol>
 *
 * <p>Before the stages: no PR or no snapshot of the head fails the job with a reason code. A side whose index is queued,
 * running or only stopped ends the job {@code FAILED: INDEX_NOT_READY}, asking for an index nobody asked for yet, and
 * the index scheduler enqueues the analyse again once both sides are ready. A side whose index failed is analysed
 * without the index: the text-level parts run and the plan is marked index-unavailable. Stages recorded while the
 * sides were in another state (an index failed then, ready now) are run again.
 *
 * <p>Events: {@code analyse-stage} per stage run, {@code analyse-outcome} {@code <status>: <code>: <reason>} at the end.
 */
public final class AnalyseHandler implements JobHandler {
    private static final System.Logger LOG = System.getLogger(AnalyseHandler.class.getName());
    private static final TypeReference<List<PlannedUnit>> UNITS = new TypeReference<>() {};

    /** The stages, in the order they run. */
    public static final List<String> STAGES = AnalyseStages.STAGES;

    /** Reason codes. */
    public static final String ANALYSED = "ANALYSED";

    public static final String ALREADY_DONE = "ALREADY_DONE";
    public static final String INDEX_NOT_READY = "INDEX_NOT_READY";
    public static final String NO_SNAPSHOT = "NO_SNAPSHOT";
    public static final String NO_PR = "NO_PR";
    public static final String JOB_NOT_FOUND = "JOB_NOT_FOUND";
    public static final String INVALID_PARAMS = "INVALID_PARAMS";

    /** IDX-2's GraphQL schema check of a commit, absent without a schema file that parsed. */
    @FunctionalInterface
    public interface SchemaChecks {
        SchemaChecks NONE = commit -> Optional.empty();

        Optional<EntryPointCheck> at(CommitSha commit);
    }

    /** Told before each stage runs, for the tests: a stage that is skipped is not told. */
    @FunctionalInterface
    public interface StageListener {
        StageListener NONE = stage -> {};

        void running(String stage);
    }

    /**
     * What the job reads and writes.
     *
     * @param jobs the job's PR and head
     * @param readiness each side's index state, and a way to ask for an index
     * @param code the index, and {@code intel} the call graph over it
     * @param findings the PR's findings, for the user's pending decisions and prior findings
     * @param facts where {@code facts.json} goes
     * @param tier1 the tier 1 facts builder sync uses, run again here first
     * @param compileErrors the index's compile errors when its facts don't hold them
     * @param overlay the overlay, for impact notes. Absent without one
     * @param surfaces the overlay's surfaces, for the surface check. Absent without an overlay
     * @param schemaChecks IDX-2's GraphQL schema check
     * @param db {@code skeptic.db}, for the stages and the plans
     */
    public record Ports(
            JobLookup jobs,
            PrSnapshots snapshots,
            GitObjects git,
            DiffSource diffs,
            IndexReadiness readiness,
            CodeFacts code,
            CodeIntel intel,
            FindingQuery findings,
            FactsStore facts,
            FactsBuilder tier1,
            Optional<CompileErrorSource> compileErrors,
            Optional<OverlayQuery> overlay,
            Optional<OverlaySurfaces> surfaces,
            SchemaChecks schemaChecks,
            DataSource db,
            JobEvents events,
            Clock clock) {}

    private final Ports ports;
    private final StoredPlans plans;
    private final AnalyseStages stages;
    private final StageListener listener;

    public AnalyseHandler(Ports ports) {
        this(ports, StageListener.NONE);
    }

    public AnalyseHandler(Ports ports, StageListener listener) {
        this.ports = ports;
        this.plans = StoredPlans.sqlite(ports.db());
        this.stages = new AnalyseStages(ports.db());
        this.listener = listener;
    }

    @Override
    public boolean isDeterministic() {
        return true;
    }

    @Override
    public List<String> stages() {
        return STAGES;
    }

    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        try {
            String reason = run(job, params, context);
            if (!reason.isEmpty()) {
                outcome(job, "SUCCEEDED", reason);
            }
        } catch (JobOutcomeException e) {
            outcome(job, e.outcome().status().name(), e.outcome().reason());
            throw e;
        }
    }

    /** Runs the job: the success reason, or empty when it stopped for a cancel. */
    private String run(JobId job, String params, JobContext context) throws JobOutcomeException {
        if (!params.isBlank() && !params.strip().equals("{}")) {
            throw fail(INVALID_PARAMS, "the analyse job takes no params");
        }
        Job row = ports.jobs().find(job).orElseThrow(() -> fail(JOB_NOT_FOUND, "no job " + job));
        if (row.prNumber().isEmpty()) {
            throw fail(NO_PR, "the analyse job has no PR");
        }
        PrNumber pr = PrNumber.of(row.prNumber().getAsInt());
        CommitSha head = head(row, pr);
        PrSnapshot snapshot = ports.snapshots()
                .at(pr, head)
                .orElseThrow(() -> fail(NO_SNAPSHOT, "PR " + pr + " has no snapshot at " + head.shortHex()));
        CommitSha base = snapshot.mergeBase();

        IndexReadiness.Side baseSide = ports.readiness().of(base);
        IndexReadiness.Side headSide = ports.readiness().of(head);
        List<String> waiting = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            IndexReadiness.Side side = i == 0 ? baseSide : headSide;
            if (side.state() == IndexReadiness.State.PENDING) {
                // A PR whose head is its merge-base asks once
                if (!side.queued() && (i == 0 || !base.equals(head))) {
                    ports.readiness().request(side.commit(), row.priority());
                }
                waiting.add((i == 0 ? "the merge-base " : "the head ")
                        + side.commit().shortHex() + ": " + side.reason());
            }
        }
        if (!waiting.isEmpty()) {
            throw fail(INDEX_NOT_READY, String.join(", ", waiting) + ". The analysis runs again once both are indexed");
        }
        String indexState = baseSide.availability() + "/" + headSide.availability();
        resetIfStale(pr, head, indexState);
        if (stages.find(pr, head, "facts")
                        .filter(c -> c.indexState().equals(indexState))
                        .isPresent()
                && plans.plan(pr, head).isPresent()) {
            STAGES.forEach(context::completeStage);
            return ALREADY_DONE + ": PR " + pr + " at " + head.shortHex() + " is already analysed";
        }

        ReviewScope scope = new ReviewScope(job, pr, base, head, Set.of());
        Run run = new Run(job, scope, snapshot, indexState, baseSide, headSide, context);
        if (!run.changes() || !run.impact() || !run.signals() || !run.plan() || !run.facts()) {
            return "";
        }
        Plan plan = plans.plan(pr, head).orElseThrow();
        return ANALYSED + ": PR " + pr + " at " + head.shortHex() + ", "
                + plan.units().size() + " units, "
                + plan.stories().size() + " stories"
                + (run.indexAvailable()
                        ? ""
                        : ", without the index (" + indexState.toLowerCase(Locale.ROOT)
                                + "): only the text-level parts ran");
    }

    /** The job's head, else the PR's latest snapshot's. */
    private CommitSha head(Job row, PrNumber pr) throws JobOutcomeException {
        Optional<String> pinned = row.headSha().map(String::strip).filter(h -> !h.isEmpty());
        if (pinned.isPresent()) {
            try {
                return CommitSha.of(pinned.get());
            } catch (IllegalArgumentException e) {
                throw fail(INVALID_PARAMS, "the job's head is not a commit");
            }
        }
        return ports.snapshots()
                .latest(pr)
                .map(PrSnapshot::head)
                .orElseThrow(() -> fail(NO_SNAPSHOT, "PR " + pr + " has no snapshot"));
    }

    /** Forgets stages recorded while an index side was in another state, such as failed then and ready now. */
    private void resetIfStale(PrNumber pr, CommitSha head, String indexState) {
        boolean stale = STAGES.stream()
                .map(stage -> stages.find(pr, head, stage))
                .flatMap(Optional::stream)
                .anyMatch(c -> !c.indexState().equals(indexState));
        if (stale) {
            int dropped = stages.reset(pr, head);
            LOG.log(
                    System.Logger.Level.INFO,
                    "PR " + pr + " at " + head.shortHex() + ": " + dropped + " analyse stages of another index state"
                            + " dropped, now " + indexState);
        }
    }

    /** One run of the stages, each read back from its stored result when an earlier run completed it. */
    private final class Run {
        private final JobId job;
        private final ReviewScope scope;
        private final PrSnapshot snapshot;
        private final String indexState;
        private final IndexReadiness.Side baseSide;
        private final IndexReadiness.Side headSide;
        private final JobContext context;
        private @Nullable PrDiff diffValue;
        private Optional<ChangeSet> changes = Optional.empty();
        private Optional<ImpactReport> impact = Optional.empty();
        private Optional<SignalReport> signals = Optional.empty();
        private Optional<PlanReport> report = Optional.empty();

        Run(
                JobId job,
                ReviewScope scope,
                PrSnapshot snapshot,
                String indexState,
                IndexReadiness.Side baseSide,
                IndexReadiness.Side headSide,
                JobContext context) {
            this.job = job;
            this.scope = scope;
            this.snapshot = snapshot;
            this.indexState = indexState;
            this.baseSide = baseSide;
            this.headSide = headSide;
            this.context = context;
        }

        /** The PR's diff, read once. */
        private PrDiff diff() {
            PrDiff read = diffValue;
            if (read == null) {
                read = ports.diffs().diff(scope.base(), scope.head());
                diffValue = read;
            }
            return read;
        }

        boolean indexAvailable() {
            return baseSide.state() == IndexReadiness.State.READY && headSide.state() == IndexReadiness.State.READY;
        }

        boolean changes() {
            changes = stored("changes", json -> AnalyseJson.read(json, ChangeSet.class));
            if (changes.isPresent()) {
                return true;
            }
            if (!start("changes")) {
                return false;
            }
            ChangeSet result = new ChangeAnalyser().analyse(scope, diff(), ports.code(), ports.git());
            complete("changes", AnalyseJson.write(result));
            changes = Optional.of(result);
            return true;
        }

        boolean impact() {
            impact = stored("impact", json -> AnalyseJson.read(json, ImpactReport.class));
            if (impact.isPresent()) {
                return true;
            }
            if (!start("impact")) {
                return false;
            }
            ImpactReport result =
                    new ImpactAnalyser().analyse(changes.orElseThrow(), ports.code(), ports.intel(), ports.overlay());
            complete("impact", AnalyseJson.write(result));
            impact = Optional.of(result);
            return true;
        }

        boolean signals() {
            signals = stored("signals", json -> AnalyseJson.read(json, SignalReport.class));
            if (signals.isPresent()) {
                return true;
            }
            if (!start("signals")) {
                return false;
            }
            SignalReport result = new SignalRunner()
                    .run(scope, diff(), changes.orElseThrow(), ports.git(), ports.code(), ports.intel());
            complete("signals", AnalyseJson.write(result));
            signals = Optional.of(result);
            return true;
        }

        boolean plan() {
            Optional<List<PlannedUnit>> units = stored("plan", json -> AnalyseJson.read(json, UNITS));
            Optional<Plan> plan = plans.plan(scope.pr(), scope.head());
            if (units.isPresent() && plan.isPresent()) {
                report = Optional.of(
                        new PlanReport(plan.get(), units.get(), changes.orElseThrow(), impact.orElseThrow()));
                return true;
            }
            if (!start("plan")) {
                return false;
            }
            PlanReport built = new PlanBuilder()
                    .build(new PlanInput(
                            scope,
                            diff(),
                            changes.orElseThrow(),
                            impact.orElseThrow(),
                            signals.orElseThrow(),
                            ports.git(),
                            ports.findings()));
            plans.save(new AnalysedPlan(
                    built.plan(),
                    scope.base(),
                    baseSide.availability(),
                    headSide.availability(),
                    job,
                    ports.clock().instant(),
                    filesWithoutSymbols(built.units())));
            complete("plan", AnalyseJson.write(built.units()));
            report = Optional.of(built);
            return true;
        }

        boolean facts() {
            if (stages.find(scope.pr(), scope.head(), "facts").isPresent()) {
                context.completeStage("facts");
                return true;
            }
            if (!start("facts")) {
                return false;
            }
            PlanReport built = report.orElseThrow();
            Set<RepoPath> changed =
                    built.changes().files().stream().map(ChangedFile::path).collect(Collectors.toSet());
            List<EntryPointFact> entryPoints = headSide.state() == IndexReadiness.State.READY
                    ? ports.code().entryPoints(scope.head())
                    : List.of();
            Optional<List<OverlaySurface>> surfaces = ports.surfaces().map(OverlaySurfaces::surfaces);
            List<FactProvider> providers = new ArrayList<>();
            providers.add(c -> ports.tier1().build(c).facts());
            providers.addAll(PlanFacts.providers(built, ports.code(), ports.compileErrors()));
            providers.add(c -> CrossCheckFacts.schema(
                    scope.head(),
                    headSide.availability(),
                    headSide.state() == IndexReadiness.State.READY
                            ? ports.schemaChecks().at(scope.head())
                            : Optional.empty(),
                    changed));
            providers.add(c ->
                    CrossCheckFacts.surfaces(scope.head(), headSide.availability(), surfaces, entryPoints, changed));
            FactsPack pack = new FactsBuilder(providers, ports.clock()).build(new FactContext(scope, snapshot, diff()));
            ports.facts().save(pack);
            complete("facts", "{\"facts\":" + pack.facts().size() + "}");
            return true;
        }

        /** The stage's stored result, empty when it has none or it no longer reads, so the stage runs again. */
        private <T> Optional<T> stored(String stage, Reader<T> reader) {
            Optional<AnalyseStages.Completed> completed = stages.find(scope.pr(), scope.head(), stage);
            if (completed.isEmpty()) {
                return Optional.empty();
            }
            try {
                T value = reader.read(completed.get().payload());
                context.completeStage(stage);
                return Optional.of(value);
            } catch (JacksonException | IllegalArgumentException e) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "The stored " + stage + " stage of PR " + scope.pr() + " at "
                                + scope.head().shortHex() + " does not read, it runs again",
                        e);
                return Optional.empty();
            }
        }

        /** False when the job was cancelled: the stage does not start. */
        private boolean start(String stage) {
            if (context.isCancelled()) {
                return false;
            }
            listener.running(stage);
            ports.events().emit(job, "analyse-stage", stage);
            return true;
        }

        private void complete(String stage, String payload) {
            stages.complete(
                    scope.pr(),
                    scope.head(),
                    stage,
                    indexState,
                    payload,
                    job,
                    ports.clock().instant());
            context.completeStage(stage);
        }
    }

    @FunctionalInterface
    private interface Reader<T> {
        T read(String json);
    }

    private void outcome(JobId job, String status, String reason) {
        try {
            ports.events().emit(job, "analyse-outcome", status + ": " + reason);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Could not record the outcome of " + job, e);
        }
    }

    /** The units holding a Java file whose symbols the index could not tell, so they list the file (UI-8). */
    static Set<String> filesWithoutSymbols(List<PlannedUnit> units) {
        return units.stream()
                .filter(u -> u.files().stream().anyMatch(f -> f.path().isJava() && !f.symbolsKnown()))
                .map(u -> u.unit().id())
                .collect(Collectors.toSet());
    }

    private static JobOutcomeException fail(String code, String reason) {
        return new JobOutcomeException(JobOutcome.failed(code + ": " + reason));
    }
}
