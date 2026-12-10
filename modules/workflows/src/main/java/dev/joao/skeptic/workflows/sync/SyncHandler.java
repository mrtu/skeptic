package dev.joao.skeptic.workflows.sync;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.core.InfrastructureException;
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
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import dev.joao.skeptic.git.MainClone;
import dev.joao.skeptic.jobs.JobContext;
import dev.joao.skeptic.jobs.JobHandler;
import dev.joao.skeptic.workflows.internal.sync.BaseBranch;
import dev.joao.skeptic.workflows.internal.sync.PreviousHead;
import dev.joao.skeptic.workflows.internal.sync.PreviousReviews;
import dev.joao.skeptic.workflows.internal.sync.RecorderGenerator;
import dev.joao.skeptic.workflows.internal.sync.RecordingClone;
import dev.joao.skeptic.workflows.internal.sync.ScriptEnvironment;
import dev.joao.skeptic.workflows.internal.sync.SkillScriptRunner;
import dev.joao.skeptic.workflows.internal.sync.SnapshotParser;
import dev.joao.skeptic.workflows.internal.sync.SyncParams;
import dev.joao.skeptic.workflows.internal.sync.SyncParams.PreviousReview;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Sync job handler (DESIGN §6.1).
 *
 * <p>Stages:
 * <ol>
 *   <li><b>refs</b> - fetch and pin the PR head and its real base branch's tip, and find the previous review
 *   <li><b>job-clone</b> - create the recording clone: shared, pinned refs, <b>no working tree</b>
 *   <li><b>recording</b> - run the skill's scripts in it with the recorders first on PATH
 *   <li><b>snapshot</b> - parse Skeptic's JSON snapshot and save via {@link PrSnapshots}
 *   <li><b>diff</b> - compute diff summary
 *   <li><b>facts</b> - build and save tier 1 facts pack
 * </ol>
 *
 * <p>The PR head is never checked out during sync (W1): the scripts run outside the sandbox, and a working tree of
 * PR content would let the PR's files be imported by {@code pr_context.sh}'s {@code python3 -}. The review job checks
 * out the head in its own clone, after recording, and runs it inside the sandbox.
 */
public final class SyncHandler implements JobHandler {

    private static final System.Logger LOG = System.getLogger(SyncHandler.class.getName());

    private final MainClone mainClone;
    private final GitObjects gitObjects;
    private final DiffSource diffSource;
    private final PrSnapshots prSnapshots;
    private final FactsBuilder factsBuilder;
    private final FactsStore factsStore;
    private final ProcessRunner processRunner;
    private final SyncSettings settings;
    private final Clock clock;
    private final RebaseVerdicts verdicts;

    /**
     * A sync that records no rebase verdict: for tests that don't look at verdicts. The app passes its
     * {@link RebaseVerdicts} to the other constructor.
     */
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
        this(
                mainClone,
                gitObjects,
                diffSource,
                prSnapshots,
                factsBuilder,
                factsStore,
                processRunner,
                settings,
                clock,
                new RebaseVerdicts() {
                    @Override
                    public void record(RebaseRecord record) {
                        // Not kept
                    }

                    @Override
                    public Optional<RebaseRecord> forHead(PrNumber pr, CommitSha head) {
                        return Optional.empty();
                    }
                });
    }

    /**
     * @param verdicts where the verdict of {@code rebase_check.sh} is stored, for each sync of a PR with a previous
     *     review (UX §3.1)
     */
    public SyncHandler(
            MainClone mainClone,
            GitObjects gitObjects,
            DiffSource diffSource,
            PrSnapshots prSnapshots,
            FactsBuilder factsBuilder,
            FactsStore factsStore,
            ProcessRunner processRunner,
            SyncSettings settings,
            Clock clock,
            RebaseVerdicts verdicts) {
        this.mainClone = mainClone;
        this.gitObjects = gitObjects;
        this.diffSource = diffSource;
        this.prSnapshots = prSnapshots;
        this.factsBuilder = factsBuilder;
        this.factsStore = factsStore;
        this.processRunner = processRunner;
        this.settings = settings;
        this.clock = clock;
        this.verdicts = verdicts;
    }

    @Override
    public void handle(JobId job, String params, JobContext context) throws Exception {
        SyncParams syncParams = SyncParams.parse(params);
        PrNumber pr = syncParams.pr();
        Map<String, String> gitEnvironment = ScriptEnvironment.forGit(System.getenv());

        // Stage: refs
        if (!context.isStageComplete("refs")) {
            if (context.isCancelled()) {
                return;
            }
            // The agent's rebase_check.sh compares against the previous review, so its head must be fetched
            Optional<PreviousReview> previousReview = syncParams
                    .previousReview()
                    .or(() -> settings.reviewsDir().flatMap(dir -> PreviousReviews.find(dir, pr)));
            Optional<CommitSha> previousHead = previousReview
                    .map(PreviousReview::head)
                    .or(() -> prSnapshots.latest(pr).map(PrSnapshot::head));

            MainClone.FetchResult fetch = mainClone.fetch(pr, syncParams.stackParents());
            // On its own, and a failure is no failure of the sync: GitHub may no longer serve it (F2-1)
            previousHead.ifPresent(sha -> PreviousHead.fetch(processRunner, mainClone.path(), gitEnvironment, pr, sha));
            CommitSha baseTip = BaseBranch.pin(
                    processRunner, mainClone.path(), gitEnvironment, syncParams.baseRef(), fetch.baseTip());

            context.completeStage(
                    "refs",
                    Optional.of(SyncParams.serialise(syncParams.withPins(fetch.head(), baseTip, previousReview))));
        }

        SyncParams pinned = SyncParams.parse(context.resumeData("refs").orElse(params));
        CommitSha head = Objects.requireNonNull(pinned.head(), "head must be present after refs stage");
        CommitSha baseTip = Objects.requireNonNull(pinned.baseTip(), "baseTip must be present after refs stage");

        Path runDir = settings.runBaseDir().resolve(job.value());
        Path repoDir = runDir.resolve("repo");
        Path replayDir = runDir.resolve("control").resolve("replay");

        // Stage: job-clone, the recording clone. It never holds a working tree
        if (!context.isStageComplete("job-clone")) {
            if (context.isCancelled()) {
                return;
            }

            CommitSha mergeBase = gitObjects
                    .mergeBase(head, baseTip)
                    .orElseThrow(() -> new InfrastructureException("merge-base not found"));

            // A clone left by an interrupted run is discarded, the stage starts again from scratch
            deleteRecursively(repoDir);
            Files.createDirectories(runDir);
            new RecordingClone(processRunner, repoDir, gitEnvironment)
                    .create(settings.mainClonePath(), settings.githubRepoUrl(), pr, pinned.baseRef(), head, baseTip);

            context.completeStage("job-clone", Optional.of(mergeBase.hex()));
        }

        CommitSha mergeBase = CommitSha.of(context.resumeData("job-clone").orElseThrow());

        // Stage: recording
        if (!context.isStageComplete("recording")) {
            if (context.isCancelled()) {
                return;
            }

            // The recorders and the scripts' TMPDIR live outside control/, which holds the review run's replay
            // shims, and are deleted after recording, so a review run can never reach the real CLIs through them.
            // Records from an interrupted attempt are discarded first.
            Path syncDir = runDir.resolve("sync");
            Path recorderBin = syncDir.resolve("bin");
            Path tmpDir = syncDir.resolve("tmp");
            deleteRecursively(replayDir);
            String snapshotJson;
            try {
                new RecorderGenerator(settings, replayDir).generate(recorderBin);
                Files.createDirectories(tmpDir);
                SkillScriptRunner scriptRunner = new SkillScriptRunner(
                        settings.skillScriptsDir(),
                        repoDir,
                        ScriptEnvironment.forScripts(System.getenv(), recorderBin, tmpDir),
                        processRunner,
                        context::isCancelled);

                // pr_context.sh --markdown, recorded for the agent's preamble
                scriptRunner.runPrContext(pr, false);

                // rebase_check.sh as the agent runs it on a re-review (a review file exists)
                Optional<PreviousReview> previous = pinned.previousReview();
                if (previous.isPresent()) {
                    // An unreachable previous SHA is an answer the agent gets too, not a failed sync (F2-1)
                    SkillScriptRunner.RebaseCheck check = scriptRunner.runRebaseCheck(
                            pr, previous.get().baseSha(), previous.get().head());
                    if (check == SkillScriptRunner.RebaseCheck.UNREACHABLE) {
                        LOG.log(
                                System.Logger.Level.WARNING,
                                "rebase_check.sh found the previous review of PR " + pr.value()
                                        + " unreachable, recorded as is");
                    }
                    // Every answer is stored, UNREACHABLE included. A resumed recording stage stores the same pair
                    // again, which replaces the verdict (UX §3.1). The base it compared from is kept, so a carry
                    // forward can refuse a verdict checked against another base than the file's (UX1-7)
                    verdicts.record(new RebaseRecord(
                            pr,
                            previous.get().head(),
                            head,
                            rebaseResult(check),
                            clock.instant(),
                            Optional.of(previous.get().baseSha())));
                }

                // pr_context.sh --json --linear, Skeptic's own snapshot
                snapshotJson = scriptRunner.runPrContext(pr, true);
            } finally {
                deleteRecursively(syncDir);
            }

            context.completeStage("recording", Optional.of(snapshotJson));
        }

        String snapshotJson = context.resumeData("recording").orElseThrow();

        // Stage: snapshot
        if (!context.isStageComplete("snapshot")) {
            if (context.isCancelled()) {
                return;
            }

            PrSnapshot snapshot =
                    SnapshotParser.parse(snapshotJson, pr, pinned.baseRef(), head, baseTip, mergeBase, clock.instant());
            prSnapshots.save(snapshot);

            context.completeStage("snapshot");
        }

        // Stage: diff
        if (!context.isStageComplete("diff")) {
            if (context.isCancelled()) {
                return;
            }

            PrDiff diff = diffSource.diff(mergeBase, head);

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

            PrSnapshot snapshot = prSnapshots
                    .at(pr, head)
                    .orElseThrow(() -> new InfrastructureException(
                            "no snapshot of PR " + pr.value() + " at " + head.hex() + " after the snapshot stage"));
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

    private static RebaseResult rebaseResult(SkillScriptRunner.RebaseCheck check) {
        return switch (check) {
            case IDENTICAL_OR_REBASE -> RebaseResult.REBASE_ONLY;
            case SUBSTANTIVE -> RebaseResult.SUBSTANTIVE;
            case UNREACHABLE -> RebaseResult.UNREACHABLE;
        };
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }
}
