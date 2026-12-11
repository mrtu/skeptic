package dev.joao.skeptic.app.api.units;

import dev.joao.skeptic.app.api.jobs.ApiProblems;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import dev.joao.skeptic.workflows.analyse.AnalysedPlan;
import dev.joao.skeptic.workflows.analyse.StoredPlans;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code GET /api/prs/{n}/units?head=}: the plan the analyse job stored for a synced head of the PR, the latest by
 * default. When that head has no plan, the newest plan of an older synced head is served with its own {@code head}, so
 * the UI shows it as behind. Each unit carries the keys of the open findings it holds ({@link UnitFindings}, joined
 * here, never stored) and whether its symbols are known ({@link AnalysedPlan#symbolsKnown}).
 *
 * <p>404 {@code PR_NOT_SYNCED} for a PR never synced, 404 {@code PLAN_NOT_FOUND} with the PR's latest ANALYSE job
 * when no plan is found, and a 404 without a code for a {@code head} that is not a synced head of the PR.
 */
@RestController
@RequestMapping(path = "/api/prs", produces = MediaType.APPLICATION_JSON_VALUE)
public class UnitsController {

    private final PrSnapshots snapshots;
    private final StoredPlans plans;
    private final FindingQuery findings;
    private final JobQueue jobs;
    private final UnitFindings join;

    public UnitsController(
            PrSnapshots snapshots,
            StoredPlans plans,
            FindingQuery findings,
            JobQueue jobs,
            GitObjects git,
            DiffSource diffs,
            LineMapper lines) {
        this.snapshots = snapshots;
        this.plans = plans;
        this.findings = findings;
        this.jobs = jobs;
        this.join = new UnitFindings(AnchorService.create(git, diffs, lines));
    }

    @GetMapping("/{n}/units")
    public ObjectNode units(@PathVariable("n") String n, @RequestParam("head") Optional<String> head) {
        PrNumber pr = PrHeads.number(n).orElseThrow(() -> UnitsProblems.prNotSynced(n));
        List<PrSnapshot> history = snapshots.history(pr);
        if (history.isEmpty()) {
            throw UnitsProblems.prNotSynced(n);
        }
        int from = 0;
        if (head.isPresent()) {
            CommitSha asked =
                    PrHeads.sha(head.get()).orElseThrow(() -> ApiProblems.notFound("Not a commit: " + head.get()));
            from = indexOf(history, asked);
            if (from < 0) {
                throw ApiProblems.notFound("PR " + n + " has no synced head " + asked.hex());
            }
        }
        // The head asked for, then each older synced head, newest first
        for (PrSnapshot snapshot : history.subList(from, history.size())) {
            Optional<AnalysedPlan> analysed = plans.analysed(pr, snapshot.head());
            if (analysed.isPresent()) {
                return json(analysed.get());
            }
        }
        throw UnitsProblems.planNotFound(
                "PR " + n + " has no plan at " + history.get(from).head().shortHex() + " or an older synced head",
                latestAnalyse(pr));
    }

    private ObjectNode json(AnalysedPlan analysed) {
        Map<String, List<FindingKey>> joined = join.join(
                analysed.plan(),
                analysed.mergeBase(),
                findings.findings(analysed.plan().pr()));
        return PlanJson.of(analysed, joined);
    }

    private static int indexOf(List<PrSnapshot> history, CommitSha head) {
        for (int i = 0; i < history.size(); i++) {
            if (history.get(i).head().equals(head)) {
                return i;
            }
        }
        return -1;
    }

    /** The PR's newest ANALYSE job, by creation then id. */
    private Optional<Job> latestAnalyse(PrNumber pr) {
        return jobs.list(JobFilter.forPr(pr.value())).stream()
                .filter(j -> j.type() == JobType.ANALYSE)
                .max(Comparator.comparing(Job::created).thenComparing(j -> j.id().value()));
    }
}
