package dev.joao.skeptic.app.api.annotations;

import dev.joao.skeptic.analyse.annotation.PlanAnnotations;
import dev.joao.skeptic.analyse.annotation.PlanAnnotations.StoredPlan;
import dev.joao.skeptic.core.annotation.AnnotationKind;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.plan.EdgeProvenance;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.core.plan.Signal;
import dev.joao.skeptic.core.plan.Story;
import dev.joao.skeptic.core.plan.StoryNode;
import dev.joao.skeptic.core.plan.StorySource;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.core.pr.ThreadComment;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryOverlay;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.annotation.FindingAnnotations;
import dev.joao.skeptic.findings.annotation.HintAnnotations;
import dev.joao.skeptic.findings.annotation.HintAnnotations.HintAnchor;
import dev.joao.skeptic.findings.annotation.HintAnnotations.StoredHint;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditOrigin;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.Proposal;
import dev.joao.skeptic.overlay.annotation.OverlayAnnotations;
import dev.joao.skeptic.workflows.annotation.ThreadAnnotations;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * A 40-file PR with every kind the page serves, at the size §3.4 estimates: 20 findings with 2 anchors and 5 flow steps,
 * 6 proposals with evidence, 30 hints, 20 GitHub threads with 50 comments, 40 signals, 10 stories of 30 nodes, and up
 * to 3 overlay notes on each of 100 changed symbols. Every file has 120 lines and three methods, {@code m1} at 5-20
 * calling {@code m2} at 40-60 calling {@code m3} at 80-100. The head rewrites lines 10 to 12 of each file and adds three
 * lines after line 50. Files 9, 19, 29 and 39 are deleted, so their refs are on the base side.
 */
final class FortyFilePr {

    static final int FILES = 40;
    static final PrNumber PR = PrNumber.of(4040);
    static final Instant AT = Instant.parse("2026-12-11T10:00:00Z");
    static final JobId JOB = JobId.of("01JF00000000000000000000J1");

    static final InMemoryGit GIT = InMemoryGit.of(spec());
    static final CommitSha BASE = GIT.sha("base");
    static final CommitSha HEAD = GIT.sha("head");

    private FortyFilePr() {}

    static String path(int i) {
        return "polymon/src/main/java/io/netspring/exp/service/ExperimentService" + i + ".java";
    }

    static boolean deleted(int i) {
        return i % 10 == 9;
    }

    static String method(int i, int m) {
        return "io.netspring.exp.service.ExperimentService" + i + "#m" + m + "(io.netspring.exp.Experiment)";
    }

    private static String text(int i, boolean head) {
        List<String> lines = new ArrayList<>(IntStream.rangeClosed(1, 120)
                .mapToObj(n -> "    // file " + i + " line " + n + " of the experiment service")
                .toList());
        if (head) {
            for (int n = 10; n <= 12; n++) {
                lines.set(n - 1, "    // file " + i + " line " + n + " rewritten in the PR");
            }
            lines.addAll(50, List.of("    added A " + i, "    added B " + i, "    added C " + i));
        }
        return lines.stream().map(l -> l + "\n").collect(Collectors.joining());
    }

    private static RepoSpec spec() {
        Map<String, String> base = new LinkedHashMap<>();
        Map<String, String> head = new LinkedHashMap<>();
        for (int i = 0; i < FILES; i++) {
            base.put(path(i), text(i, false));
            if (!deleted(i)) {
                head.put(path(i), text(i, true));
            }
        }
        return RepoSpec.builder()
                .commit("base", List.of(), base)
                .commit("head", List.of("base"), head)
                .build();
    }

    static InMemoryCodeFacts facts() {
        InMemoryCodeFacts facts = new InMemoryCodeFacts();
        for (CommitSha commit : List.of(BASE, HEAD)) {
            InMemoryCodeFacts.CommitFacts at = facts.at(commit);
            for (int i = 0; i < FILES; i++) {
                if (commit.equals(HEAD) && deleted(i)) {
                    continue;
                }
                at.type("io.netspring.exp.service.ExperimentService" + i, path(i), 1, 120)
                        .method(method(i, 1), path(i), 5, 20)
                        .method(method(i, 2), path(i), 40, 60)
                        .method(method(i, 3), path(i), 80, 100)
                        .call(method(i, 1), method(i, 2), path(i), 15)
                        .call(method(i, 2), method(i, 3), path(i), 45);
            }
        }
        return facts;
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static Anchor anchor(int i, int start, int end, AnchorRole role) {
        CommitSha commit = deleted(i) ? BASE : HEAD;
        Side side = deleted(i) ? Side.BASE : Side.HEAD;
        String text = new String(GIT.blob(commit, RepoPath.of(path(i))).orElseThrow(), StandardCharsets.UTF_8);
        String quoted = String.join("\n", List.of(text.split("\n", -1)).subList(start - 1, end));
        return new Anchor(commit, RepoPath.of(path(i)), side, LineRange.of(start, end), sha256(quoted), role, false);
    }

    static String key(int n) {
        return "01JF0000000000000000F" + String.format("%05d", n);
    }

    static List<FindingView> findings() {
        List<FindingView> views = new ArrayList<>();
        Severity[] severities = Severity.values();
        for (int n = 0; n < 20; n++) {
            int i = n * 2 % FILES;
            int j = (i + 3) % FILES;
            Severity severity = severities[n % severities.length];
            List<FlowStep> flow = List.of(
                    new FlowStep(
                            Optional.of(SymbolId.of(method(i, 1))),
                            Optional.empty(),
                            OptionalInt.empty(),
                            "The request enters the experiment service here",
                            false),
                    new FlowStep(
                            Optional.empty(),
                            Optional.of(RepoPath.of(path(i))),
                            OptionalInt.of(11),
                            "The rewritten guard no longer checks the organisation",
                            false),
                    new FlowStep(
                            Optional.of(SymbolId.of(method(i, 2))),
                            Optional.empty(),
                            OptionalInt.empty(),
                            "The save reaches the store without a tenant scope",
                            false),
                    new FlowStep(
                            Optional.of(SymbolId.of(method(j, 3))),
                            Optional.empty(),
                            OptionalInt.empty(),
                            "The DAO writes the row",
                            false),
                    new FlowStep(
                            Optional.empty(),
                            Optional.of(RepoPath.of(path(j))),
                            OptionalInt.of(52),
                            "The new lines read it back",
                            true));
            views.add(new FindingView(
                    FindingKey.of(key(n)),
                    PR,
                    FindingFileId.parse(PR.value() + "-" + severity.letter() + (n + 1)),
                    severity,
                    "Experiment " + n + " is saved without checking the caller's organisation <b>at all</b>",
                    Optional.of(Introduced.INTRODUCED),
                    n % 5 == 1 ? FindingOrigin.HUMAN : FindingOrigin.SUBMISSION,
                    n % 7 == 3 ? FindingStatus.FIXED : FindingStatus.OPEN,
                    List.of(anchor(i, 10, 11, AnchorRole.PRIMARY), anchor(j, 51, 52, AnchorRole.RELATED)),
                    flow));
        }
        return views;
    }

    static List<Proposal> proposals() {
        List<Proposal> proposals = new ArrayList<>();
        for (int n = 0; n < 6; n++) {
            int i = 9 + n * 10 % 40;
            PendingEdit edit = new PendingEdit(
                    EditId.of("01JF0000000000000000E" + String.format("%05d", n)),
                    PR,
                    FindingKey.of(key(n)),
                    new EditPayload.Text(
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty(),
                            List.of(
                                    anchor(i % FILES, 30, 31, AnchorRole.RELATED),
                                    anchor((i + 1) % FILES, 70, 72, AnchorRole.RELATED))),
                    "claude-opus-5-5",
                    AT,
                    EditOrigin.AGENT_PROPOSAL,
                    Optional.of(
                            new PendingEdit.Proposed(JOB, Optional.empty(), "The removed check was the only guard")));
            proposals.add(new Proposal(
                    edit,
                    ProposalKind.EVIDENCE,
                    new Proposal.Basis(FindingStatus.OPEN, Severity.WARNING, Optional.empty(), List.of()),
                    List.of()));
        }
        return proposals;
    }

    static List<StoredHint> hints() {
        List<StoredHint> hints = new ArrayList<>();
        String[] kinds = {"INTENT", "RISK", "QUESTION", "USE_CASE", "TEST_GAP"};
        for (int n = 0; n < 30; n++) {
            int i = n % FILES;
            Anchor a = anchor(i, 51, 53, AnchorRole.PRIMARY);
            hints.add(new StoredHint(
                    "01JF0000000000000000H" + String.format("%05d", n),
                    JOB,
                    HEAD,
                    kinds[n % kinds.length],
                    "Check what calls the new lines of ExperimentService" + i + " before trusting them",
                    "ACTIVE",
                    Optional.of(new HintAnchor(a.side(), a.path(), a.lines(), a.quotedSha256()))));
        }
        return hints;
    }

    static InMemoryPrSnapshots snapshots() {
        List<ReviewThread> threads = new ArrayList<>();
        for (int n = 0; n < 20; n++) {
            int i = (n * 3) % FILES;
            List<ThreadComment> comments = new ArrayList<>();
            for (int c = 0; c < (n < 10 ? 3 : 2); c++) {
                comments.add(new ThreadComment("reviewer" + c, "Could this race when two saves land at once?", AT));
            }
            threads.add(new ReviewThread(
                    "thread-" + (n + 1),
                    Optional.of(RepoPath.of(path(i))),
                    Optional.of(deleted(i) ? 30 : 52),
                    n % 3 == 0,
                    comments));
        }
        PrContext context = new PrContext(
                PR, "A 40-file PR", "alice", "", "OPEN", "master", BASE, List.of(), List.of(), List.of(), threads);
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        snapshots.save(new PrSnapshot(PR, "A 40-file PR", "alice", "u", "master", HEAD, BASE, BASE, AT, context));
        return snapshots;
    }

    static StoredPlan plan() {
        List<ReviewUnit> units = new ArrayList<>();
        List<SymbolId> changed = new ArrayList<>();
        for (int i = 0; i < FILES; i++) {
            List<SymbolId> symbols = new ArrayList<>();
            for (int m = 1; m <= 3 && changed.size() < 100; m++) {
                symbols.add(SymbolId.of(method(i, m)));
                changed.add(SymbolId.of(method(i, m)));
            }
            units.add(new ReviewUnit(
                    "U" + (i + 1),
                    i + 1,
                    1.0,
                    "ExperimentService" + i,
                    symbols,
                    List.of(RepoPath.of(path(i))),
                    List.of(new Signal(
                            i % 2 == 0 ? "broad-catch" : "new-public-api",
                            i % 3 == 0 ? Optional.of(SymbolId.of(method(i, 1))) : Optional.empty(),
                            Optional.of(RepoPath.of(path(i))),
                            i % 3 == 1 ? OptionalInt.of(11) : OptionalInt.empty(),
                            "A catch-all in ExperimentService" + i + " swallows the store's failure",
                            0.5)),
                    "{\"symbols\":[]}"));
        }
        List<Story> stories = new ArrayList<>();
        for (int s = 0; s < 10; s++) {
            List<StoryNode> tree = new ArrayList<>();
            for (int n = 0; n < 30; n++) {
                int i = (s * 4 + n / 3) % FILES;
                SymbolId symbol = SymbolId.of(method(i, 1 + n % 3));
                OptionalInt parent = n == 0 ? OptionalInt.empty() : OptionalInt.of(n - 1);
                tree.add(new StoryNode(
                        n,
                        parent,
                        n == 0 ? StoryNode.Kind.ENTRY_POINT : StoryNode.Kind.CALL,
                        Optional.of(symbol),
                        symbol.simpleName(),
                        n % 3 == 0,
                        n % 3 == 0 ? List.of("body") : List.of(),
                        Optional.empty(),
                        n == 0 ? Optional.empty() : Optional.of(EdgeProvenance.RESOLVED),
                        Optional.empty(),
                        List.of(),
                        OptionalInt.empty(),
                        n % 10 == 5));
            }
            stories.add(new Story(
                    "S" + (s + 1),
                    s + 1,
                    Story.Kind.CROSS_CUTTING,
                    "Saving an experiment " + s,
                    Optional.empty(),
                    Optional.empty(),
                    StorySource.BOTH,
                    List.of(),
                    List.of(),
                    1.0,
                    tree,
                    List.of(),
                    true,
                    List.of()));
        }
        Plan plan = new Plan(PR, HEAD, units, List.of(), List.of(), stories, List.of());
        return new StoredPlan(plan, BASE, Optional.of(JOB), AT);
    }

    static InMemoryOverlay overlay() {
        InMemoryOverlay overlay = new InMemoryOverlay(Optional.of(BASE));
        for (int i = 0; i < FILES; i++) {
            for (int m = 1; m <= 3; m++) {
                Optional<SymbolId> symbol = Optional.of(SymbolId.of(method(i, m)));
                Optional<RepoPath> file = Optional.of(RepoPath.of(path(i)));
                overlay.note(new OverlayNote(
                        "polymon",
                        "contract",
                        symbol,
                        file,
                        "Every write is scoped to the caller's organisation",
                        false));
                if (m == 1) {
                    overlay.note(new OverlayNote(
                            "polymon", "logic", symbol, file, "Retries once on a conflict, then gives up", i % 5 == 4));
                    overlay.note(new OverlayNote(
                            "polymon",
                            "flag",
                            symbol,
                            file,
                            "Security boundary: checks the organisation " + path(i) + ":12",
                            false));
                }
            }
        }
        return overlay;
    }

    /** The page over the real providers and resolver. */
    static AnnotationPages pages() {
        AnchorService anchors = AnchorService.create(GIT, GIT, GIT);
        List<FindingView> views = findings();
        FindingAnnotations findings = new FindingAnnotations(new Fixed(views), pr -> proposals(), anchors, () -> "f");
        HintAnnotations hints = new HintAnnotations(
                new HintAnnotations.HintSource() {
                    @Override
                    public List<StoredHint> hints(PrNumber pr) {
                        return FortyFilePr.hints();
                    }

                    @Override
                    public String version(PrNumber pr) {
                        return "h";
                    }
                },
                (pr, head) -> Optional.of(BASE),
                anchors);
        InMemoryPrSnapshots snapshots = snapshots();
        ThreadAnnotations threads = new ThreadAnnotations(snapshots, (pr, head) -> Map.of());
        StoredPlan stored = plan();
        PlanAnnotations plan = new PlanAnnotations((pr, head) -> Optional.of(stored));
        OverlayAnnotations overlay = OverlayAnnotations.of(
                overlay(),
                (pr, head) -> PlanAnnotations.changedSymbols(Optional.of(stored))
                        .map(s -> new OverlayAnnotations.Symbols(s, AT)),
                () -> Optional.of(AT));
        return new AnnotationPages(
                List.of(
                        new AnnotationSourceSpec(findings, (pr, head) -> "f"),
                        new AnnotationSourceSpec(hints, (pr, head) -> "h"),
                        new AnnotationSourceSpec(threads, (pr, head) -> "t"),
                        new AnnotationSourceSpec(plan, (pr, head) -> "p"),
                        new AnnotationSourceSpec(overlay, (pr, head) -> "o"),
                        new AnnotationSourceSpec(
                                new NotServed("graph-notes", Set.of(AnnotationKind.GRAPH_NOTE), "Not kept yet"),
                                (pr, head) -> "none"),
                        new AnnotationSourceSpec(
                                new NotServed("explanation", Set.of(AnnotationKind.STAGE_NOTE), "Not served yet"),
                                (pr, head) -> "none")),
                GIT,
                GIT,
                GIT,
                facts(),
                (pr, head) -> Map.of());
    }

    static AnnotationPages.Request request() {
        return new AnnotationPages.Request(PR, HEAD, BASE, Set.of(), Set.of(), Set.of());
    }

    /** A query port over fixed findings. */
    private record Fixed(List<FindingView> views) implements FindingQuery {
        @Override
        public List<FindingView> findings(PrNumber pr) {
            return pr.equals(PR) ? views : List.of();
        }

        @Override
        public Optional<FindingView> finding(FindingKey key) {
            return views.stream().filter(v -> v.key().equals(key)).findFirst();
        }

        @Override
        public List<FindingSubmission> submissions(JobId job) {
            return List.of();
        }

        @Override
        public Map<FindingFileId, FindingView> pendingDecisions(PrNumber pr) {
            return Map.of();
        }

        @Override
        public Map<FindingFileId, Disposition> latestDispositions(PrNumber pr) {
            return Map.of();
        }
    }
}
