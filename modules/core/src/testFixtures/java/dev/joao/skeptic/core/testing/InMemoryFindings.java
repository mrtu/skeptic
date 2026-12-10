package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.HintSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Introduced;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** {@link SubmissionSink} and {@link FindingQuery} in memory, validating against git like the real one. */
public final class InMemoryFindings implements SubmissionSink, FindingQuery {
    private final GitObjects git;
    private final DiffSource diffs;
    private final UlidGenerator ids;
    private final Map<FindingKey, FindingView> findings = new LinkedHashMap<>();
    private final List<DispositionSubmission> dispositions = new ArrayList<>();
    private final List<HintSubmission> hints = new ArrayList<>();
    private final Map<JobId, Map<dev.joao.skeptic.core.model.FindingFileId, FindingSubmission>> submissions =
            new LinkedHashMap<>();
    private final Map<JobId, Integer> hintCounts = new LinkedHashMap<>();
    /** Jobs whose drafts were discarded and that have not submitted since (F11-2). */
    private final java.util.Set<JobId> discarded = new java.util.HashSet<>();
    /** Drafts with a pending edit: the user's, which no discard removes and no other job's submission takes. */
    private final java.util.Set<FindingKey> edited = new java.util.HashSet<>();
    /** The findings each job's submissions wrote to. */
    private final Map<JobId, java.util.Set<FindingKey>> written = new LinkedHashMap<>();

    public InMemoryFindings(GitObjects git, DiffSource diffs, UlidGenerator ids) {
        this.git = git;
        this.diffs = diffs;
        this.ids = ids;
    }

    @Override
    public synchronized SubmissionResult submitFinding(ReviewScope scope, FindingSubmission s) {
        List<String> errors = new ArrayList<>();
        if (!s.id().pr().equals(scope.pr())) {
            errors.add("finding id " + s.id() + " is not for PR " + scope.pr());
        }
        if (s.title().isBlank()) {
            errors.add("title is blank");
        }
        long primaries =
                s.anchors().stream().filter(a -> a.role() == AnchorRole.PRIMARY).count();
        if (primaries != 1) {
            errors.add("exactly one primary anchor is required, found " + primaries);
        }
        PrDiff diff = diffs.diff(scope.base(), scope.head());
        for (AnchorInput a : s.anchors()) {
            checkAnchor(scope, diff, a, errors);
            if (a.role() == AnchorRole.PRIMARY && s.introduced() != Introduced.PRE_EXISTING && !touchesDiff(diff, a)) {
                errors.add("primary anchor " + a.path() + ":" + a.lines()
                        + " is outside the diff. Mark the finding pre-existing or anchor it on a changed line");
            }
        }
        if (!errors.isEmpty()) {
            return new SubmissionResult.Rejected(errors);
        }
        Map<dev.joao.skeptic.core.model.FindingFileId, FindingSubmission> ofJob =
                submissions.getOrDefault(scope.job(), Map.of());
        if (!ofJob.containsKey(s.id()) && ofJob.size() >= MAX_FINDINGS_PER_JOB) {
            return new SubmissionResult.Rejected(List.of("this job already submitted " + MAX_FINDINGS_PER_JOB
                    + " findings, the most one review may. Resubmit an existing id to change it"));
        }
        // One finding per file id per PR (DESIGN D8): a resubmission or a re-review keeps the key
        Optional<FindingView> current = findings.values().stream()
                .filter(f -> f.pr().equals(scope.pr()) && f.fileId().equals(Optional.of(s.id())))
                .findFirst();
        if (current.isPresent()
                && edited.contains(current.get().key())
                && !written.getOrDefault(scope.job(), java.util.Set.of())
                        .contains(current.get().key())) {
            // A draft another job wrote and the user edited is theirs: it gives up the id (N19-1)
            FindingView f = current.get();
            findings.put(
                    f.key(),
                    new FindingView(
                            f.key(),
                            f.pr(),
                            Optional.empty(),
                            f.severity(),
                            f.title(),
                            f.introduced(),
                            f.origin(),
                            f.status(),
                            f.anchors(),
                            f.flow()));
            current = Optional.empty();
        }
        Optional<FindingKey> existing = current.map(FindingView::key);
        FindingKey key = existing.orElseGet(() -> FindingKey.of(ids.next()));
        submissions.computeIfAbsent(scope.job(), j -> new LinkedHashMap<>()).put(s.id(), s);
        written.computeIfAbsent(scope.job(), j -> new java.util.HashSet<>()).add(key);
        discarded.remove(scope.job());
        if (current.isPresent()
                && !(current.get().origin() == FindingOrigin.SUBMISSION
                        && current.get().status() == FindingStatus.DRAFT)) {
            // A merged finding changes only through the merge after promotion (F5-1)
            return new SubmissionResult.Accepted(key.value());
        }
        List<Anchor> anchors = s.anchors().stream()
                .map(a -> {
                    CommitSha commit = a.side() == Side.HEAD ? scope.head() : diff.mergeBase();
                    String actualText = git.blob(commit, a.path())
                            .map(bytes -> new String(bytes, StandardCharsets.UTF_8))
                            .map(content -> {
                                List<String> lines = List.of(content.split("\n", -1));
                                return String.join(
                                        "\n",
                                        lines.subList(
                                                a.lines().start() - 1, a.lines().end()));
                            })
                            .orElse("");
                    return new Anchor(commit, a.path(), a.side(), a.lines(), sha256(actualText), a.role(), false);
                })
                .toList();
        findings.put(
                key,
                new FindingView(
                        key,
                        scope.pr(),
                        Optional.of(s.id()),
                        s.severity(),
                        s.title(),
                        s.introduced(),
                        current.map(FindingView::origin).orElse(FindingOrigin.SUBMISSION),
                        current.map(FindingView::status).orElse(FindingStatus.DRAFT),
                        anchors,
                        s.flow()));
        return new SubmissionResult.Accepted(key.value());
    }

    @Override
    public synchronized SubmissionResult submitDisposition(ReviewScope scope, DispositionSubmission s) {
        List<String> errors = new ArrayList<>();
        if (!scope.previousIds().contains(s.id())) {
            errors.add(s.id() + " is not in the previous review");
        }
        if (s.rationale().isBlank()) {
            errors.add("rationale is blank");
        }
        if (!errors.isEmpty()) {
            return new SubmissionResult.Rejected(errors);
        }
        dispositions.removeIf(d -> d.id().equals(s.id()));
        dispositions.add(s);
        return new SubmissionResult.Accepted(s.id().toString());
    }

    @Override
    public synchronized SubmissionResult submitHint(ReviewScope scope, HintSubmission s) {
        List<String> errors = new ArrayList<>();
        if (s.text().isBlank()) {
            errors.add("text is blank");
        }
        if (s.text().length() > HintSubmission.MAX_TEXT) {
            errors.add("text is longer than " + HintSubmission.MAX_TEXT + " characters");
        }
        s.anchor().ifPresent(a -> checkAnchor(scope, diffs.diff(scope.base(), scope.head()), a, errors));
        if (!errors.isEmpty()) {
            return new SubmissionResult.Rejected(errors);
        }
        int stored = hintCounts.getOrDefault(scope.job(), 0);
        if (stored >= MAX_HINTS_PER_JOB) {
            return new SubmissionResult.Rejected(
                    List.of("this job already submitted " + MAX_HINTS_PER_JOB + " hints, the most one review may"));
        }
        hintCounts.put(scope.job(), stored + 1);
        hints.add(s);
        return new SubmissionResult.Accepted("hint-" + hints.size());
    }

    private void checkAnchor(ReviewScope scope, PrDiff diff, AnchorInput a, List<String> errors) {
        CommitSha commit = a.side() == Side.HEAD ? scope.head() : diff.mergeBase();
        Optional<byte[]> blob = git.blob(commit, a.path());
        if (blob.isEmpty()) {
            errors.add(a.path() + " does not exist at " + a.side());
            return;
        }
        List<String> lines = List.of(new String(blob.get(), StandardCharsets.UTF_8).split("\n", -1));
        LineRange r = a.lines();
        if (r.end() > lines.size()) {
            errors.add(a.path() + ":" + r + " is past the end of the file");
            return;
        }
        String actual = String.join("\n", lines.subList(r.start() - 1, r.end()));
        if (!actual.equals(a.quotedText())) {
            errors.add(a.path() + ":" + r + " does not match the quoted text (expected exact match)");
        }
    }

    private static boolean touchesDiff(PrDiff diff, AnchorInput a) {
        return diff.file(a.path()).stream()
                .flatMap(f -> f.hunks().stream())
                .flatMap(h -> h.lines().stream())
                .filter(l -> l.kind() != DiffLine.Kind.CONTEXT)
                .anyMatch(l -> {
                    var n = a.side() == Side.HEAD ? l.headLine() : l.baseLine();
                    return n.isPresent() && a.lines().contains(n.getAsInt());
                });
    }

    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public synchronized List<FindingView> findings(PrNumber pr) {
        return findings.values().stream()
                .filter(f -> f.pr().equals(pr))
                .sorted(Comparator.comparing(FindingView::severity)
                        .thenComparing(f -> f.fileId().map(id -> id.n()).orElse(Integer.MAX_VALUE))
                        .thenComparing(f -> f.key().value()))
                .toList();
    }

    @Override
    public synchronized Optional<FindingView> finding(FindingKey key) {
        return Optional.ofNullable(findings.get(key));
    }

    @Override
    public synchronized Map<dev.joao.skeptic.core.model.FindingFileId, FindingView> pendingDecisions(PrNumber pr) {
        return findings.values().stream()
                .filter(f -> f.pr().equals(pr) && f.status() == FindingStatus.OPEN)
                .filter(f -> f.fileId().isPresent())
                .collect(LinkedHashMap::new, (map, f) -> map.put(f.fileId().get(), f), LinkedHashMap::putAll);
    }

    @Override
    public synchronized Map<dev.joao.skeptic.core.model.FindingFileId, dev.joao.skeptic.core.model.Disposition>
            latestDispositions(PrNumber pr) {
        return dispositions.stream()
                .filter(d -> d.id().pr().equals(pr))
                .collect(LinkedHashMap::new, (map, d) -> map.put(d.id(), d.disposition()), LinkedHashMap::putAll);
    }

    @Override
    public synchronized int discardDrafts(JobId job) {
        var ids = submissions.getOrDefault(job, Map.of()).keySet();
        discarded.add(job);
        // A draft another job submitted too, and has not discarded, is still that job's (F11-2)
        java.util.Set<dev.joao.skeptic.core.model.FindingFileId> held = new java.util.HashSet<>();
        submissions.forEach((other, theirs) -> {
            if (!discarded.contains(other)) {
                held.addAll(theirs.keySet());
            }
        });
        List<FindingKey> drafts = findings.values().stream()
                .filter(f -> f.origin() == FindingOrigin.SUBMISSION && f.status() == FindingStatus.DRAFT)
                .filter(f -> f.fileId().isPresent() && ids.contains(f.fileId().get()))
                .filter(f -> !held.contains(f.fileId().get()))
                .filter(f -> !edited.contains(f.key()))
                .map(FindingView::key)
                .toList();
        drafts.forEach(findings::remove);
        return drafts.size();
    }

    @Override
    public synchronized List<FindingSubmission> submissions(JobId job) {
        return List.copyOf(submissions.getOrDefault(job, Map.of()).values());
    }

    /**
     * What a user's pending edit does to a draft: no discard removes it any more, and another job's submission of
     * its id gets a finding of its own (F16-1, N19-1).
     */
    public synchronized void userEdits(FindingKey key) {
        if (!findings.containsKey(key)) {
            throw new IllegalArgumentException("no finding " + key);
        }
        edited.add(key);
    }

    /**
     * What a review's merge does to a finding: it now has {@code origin} and {@code status}, and later submissions
     * no longer change it live.
     */
    public synchronized void merged(FindingKey key, FindingOrigin origin, FindingStatus status) {
        FindingView f = findings.get(key);
        if (f == null) {
            throw new IllegalArgumentException("no finding " + key);
        }
        findings.put(
                key,
                new FindingView(
                        f.key(),
                        f.pr(),
                        f.fileId(),
                        f.severity(),
                        f.title(),
                        f.introduced(),
                        origin,
                        status,
                        f.anchors(),
                        f.flow()));
    }

    public synchronized List<DispositionSubmission> dispositions() {
        return List.copyOf(dispositions);
    }

    public synchronized List<HintSubmission> hints() {
        return List.copyOf(hints);
    }
}
