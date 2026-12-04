package dev.joao.skeptic.workflows.sync;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactsPack;
import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.git.JobClone;
import dev.joao.skeptic.git.MainClone;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.workflows.internal.sync.RecorderGenerator;
import dev.joao.skeptic.workflows.internal.sync.SkillScriptRunner;
import dev.joao.skeptic.workflows.internal.sync.SnapshotParser;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Sync job handler (DESIGN §6.1).
 *
 * <p>Stages:
 * <ol>
 *   <li><b>refs</b> - fetch and pin refs via {@link MainClone}
 *   <li><b>job-clone</b> - create per-job clone via {@link JobClone}
 *   <li><b>recording</b> - run skill preamble scripts with recorder on PATH
 *   <li><b>snapshot</b> - parse Skeptic's JSON snapshot and save via {@link PrSnapshots}
 *   <li><b>diff</b> - compute diff summary
 *   <li><b>facts</b> - build and save tier 1 facts pack
 * </ol>
 */
public final class SyncHandler implements JobHandler {

    private final MainClone mainClone;
    private final GitObjects gitObjects;
    private final DiffSource diffSource;
    private final PrSnapshots prSnapshots;
    private final FactsBuilder factsBuilder;
    private final FactsStore factsStore;
    private final ProcessRunner processRunner;
    private final SyncSettings settings;
    private final Clock clock;

    public SyncHandler(
            MainClone mainClone,
            GitObjects gitObjects,
            DiffSource diffSource,
            PrSnapshots prSnapshots,
            FactsBuilder factsBuilder,
            FactsStore factsStore,
            ProcessRunner processRunner,
            SyncSettings settings,
            Clock clock) {
        this.mainClone = mainClone;
        this.gitObjects = gitObjects;
        this.diffSource = diffSource;
        this.prSnapshots = prSnapshots;
        this.factsBuilder = factsBuilder;
        this.factsStore = factsStore;
        this.processRunner = processRunner;
        this.settings = settings;
        this.clock = clock;
    }

    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        SyncParams syncParams = SyncParams.parse(params);
        PrNumber pr = syncParams.pr();

        // Stage: refs
        if (!context.isStageComplete("refs")) {
            if (context.isCancelled()) {
                return;
            }
            Optional<PrSnapshot> previous = prSnapshots.latest(pr);
            Optional<CommitSha> previousHead = previous.map(PrSnapshot::head);

            MainClone.FetchResult fetch = mainClone.fetch(pr, syncParams.stackParents(), previousHead);

            context.completeStage(
                    "refs",
                    Optional.of(SyncParams.serialise(new SyncParams(
                            pr, fetch.head(), fetch.baseTip(), syncParams.baseRef(), syncParams.stackParents()))));
        }

        SyncParams updatedParams = SyncParams.parse(context.resumeData("refs").orElse(params));
        CommitSha head =
                java.util.Objects.requireNonNull(updatedParams.head(), "head must be present after refs stage");
        CommitSha baseTip =
                java.util.Objects.requireNonNull(updatedParams.baseTip(), "baseTip must be present after refs stage");

        // Stage: job-clone
        Path runDir = settings.runBaseDir().resolve(job.value());
        Path repoDir = runDir.resolve("repo");
        Path controlDir = runDir.resolve("control");
        Path replayDir = controlDir.resolve("replay");

        if (!context.isStageComplete("job-clone")) {
            if (context.isCancelled()) {
                return;
            }

            CommitSha mergeBase = gitObjects
                    .mergeBase(head, baseTip)
                    .orElseThrow(() -> new dev.joao.skeptic.core.InfrastructureException("merge-base not found"));

            // A clone left by an interrupted run is discarded, the stage starts again from scratch
            deleteRecursively(repoDir);
            java.nio.file.Files.createDirectories(runDir);
            JobClone jobClone = new JobClone(processRunner, repoDir, mainClone.path(), settings.githubRepoUrl());
            jobClone.create(pr, updatedParams.baseRef(), head, baseTip);

            context.completeStage("job-clone", Optional.of(mergeBase.hex()));
        }

        CommitSha mergeBase = CommitSha.of(context.resumeData("job-clone").orElseThrow());

        // Stage: recording
        if (!context.isStageComplete("recording")) {
            if (context.isCancelled()) {
                return;
            }

            // The recorders live outside control/, which holds the review run's replay shims, and are deleted
            // after recording, so a review run can never reach the real CLIs through them. Records from an
            // interrupted attempt are discarded first.
            Path recorderBin = runDir.resolve("sync/bin");
            deleteRecursively(replayDir);
            String snapshotJson;
            try {
                new RecorderGenerator(settings, replayDir).generate(recorderBin);
                SkillScriptRunner scriptRunner = new SkillScriptRunner(
                        settings.skillScriptsDir(), repoDir, recorderBin, processRunner, context::isCancelled);

                // pr_context.sh --markdown, recorded for the agent's preamble
                scriptRunner.runPrContext(pr, false);

                // rebase_check.sh on a re-review
                Optional<PrSnapshot> previousSnapshot = prSnapshots.latest(pr);
                if (previousSnapshot.isPresent()
                        && !previousSnapshot.get().head().equals(head)) {
                    PrSnapshot prev = previousSnapshot.get();
                    scriptRunner.runRebaseCheck(pr, prev.mergeBase(), prev.head(), mergeBase, head);
                }

                // pr_context.sh --json --linear, Skeptic's own snapshot
                snapshotJson = scriptRunner.runPrContext(pr, true);
            } finally {
                deleteRecursively(runDir.resolve("sync"));
            }

            context.completeStage("recording", Optional.of(snapshotJson));
        }

        String snapshotJson = context.resumeData("recording").orElseThrow();

        // Stage: snapshot
        if (!context.isStageComplete("snapshot")) {
            if (context.isCancelled()) {
                return;
            }

            PrSnapshot snapshot = parseSnapshot(snapshotJson, head, baseTip, mergeBase);
            prSnapshots.save(snapshot);

            context.completeStage("snapshot");
        }

        // Stage: diff
        if (!context.isStageComplete("diff")) {
            if (context.isCancelled()) {
                return;
            }

            PrDiff diff = diffSource.diff(mergeBase, head);

            // Compute stats by iterating files and their hunks
            int linesAdded = diff.files().stream().mapToInt(f -> f.additions()).sum();
            int linesRemoved =
                    diff.files().stream().mapToInt(f -> f.deletions()).sum();

            // Store diff summary as stage payload for later retrieval
            String diffSummary = String.format("%d files, +%d -%d", diff.files().size(), linesAdded, linesRemoved);

            context.completeStage("diff", Optional.of(diffSummary));
        }

        // Stage: facts
        if (!context.isStageComplete("facts")) {
            if (context.isCancelled()) {
                return;
            }

            PrSnapshot snapshot = prSnapshots.at(pr, head).orElseThrow();
            PrDiff diff = diffSource.diff(mergeBase, head);
            ReviewScope scope = new ReviewScope(job, pr, mergeBase, head, Set.of());
            FactContext factContext = new FactContext(scope, snapshot, diff);

            FactsPack pack = factsBuilder.build(factContext);
            factsStore.save(pack);

            context.completeStage("facts");
        }
    }

    @Override
    public boolean isDeterministic() {
        return true;
    }

    @Override
    public List<String> stages() {
        return List.of("refs", "job-clone", "recording", "snapshot", "diff", "facts");
    }

    private static void deleteRecursively(Path dir) throws java.io.IOException {
        if (!java.nio.file.Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (java.util.stream.Stream<Path> paths = java.nio.file.Files.walk(dir)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                java.nio.file.Files.delete(path);
            }
        }
    }

    private PrSnapshot parseSnapshot(String json, CommitSha head, CommitSha baseTip, CommitSha mergeBase) {
        return SnapshotParser.parse(json, head, baseTip, mergeBase, clock.instant());
    }
}
