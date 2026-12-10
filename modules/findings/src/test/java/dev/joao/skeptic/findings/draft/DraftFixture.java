package dev.joao.skeptic.findings.draft;

import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.id.UlidGenerator;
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
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.store.TestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * PR 101 of {@code fixtures/review-files/} over a repository in memory, with the store's findings given by hand.
 *
 * <ul>
 *   <li>{@code base}: {@code Calculator.java} (10 lines), {@code StringHelper.java}, {@code Old.java}, the unchanged
 *       {@code Guide.md}.
 *   <li>{@code head}: {@code Calculator.java} grown to 30 lines, {@code User.java} (25 lines) and {@code README.txt}
 *       added, {@code StringHelper.java} edited, {@code Old.java} deleted, a binary {@code logo.png} added.
 *   <li>{@code head2}: two lines inserted at the top of {@code Calculator.java} (101-W1 moves), line 10 of
 *       {@code User.java} edited (101-W2 is lost), {@code README.txt} unchanged.
 * </ul>
 */
final class DraftFixture implements AutoCloseable {
    static final PrNumber PR = PrNumber.of(101);
    static final Path REVIEW_FILES =
            Path.of("../../fixtures/review-files").toAbsolutePath().normalize();
    static final String CALC = "src/main/java/io/example/core/Calculator.java";
    static final String USER = "src/main/java/io/example/model/User.java";
    static final String README = "README.txt";
    static final String HELPER = "src/main/java/io/example/helpers/StringHelper.java";
    static final String OLD = "src/main/java/io/example/Old.java";
    static final String GUIDE = "docs/Guide.md";
    static final String LOGO = "logo.png";

    final MutableClock clock = new MutableClock(Instant.parse("2026-12-10T09:00:00Z"));
    final UlidGenerator ids = new UlidGenerator(clock);
    final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    final InMemoryGit git = InMemoryGit.of(spec());
    final InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
    final Findings findings = new Findings();
    final Map<PrNumber, byte[]> reviewFiles = new ConcurrentHashMap<>();
    /** The PR's pending human-pass edits, in the order made. */
    final List<dev.joao.skeptic.findings.edits.PendingEdit> pending = new java.util.concurrent.CopyOnWriteArrayList<>();

    final ReviewDrafts drafts = FindingsModule.reviewDrafts(
            db.dataSource(),
            snapshots,
            findings,
            pr -> Optional.ofNullable(reviewFiles.get(pr)),
            AnchorService.create(git, git, git),
            git,
            git,
            pr -> pending.stream().filter(e -> e.pr().equals(pr)).toList(),
            clock);

    /** A pending edit of the store's finding with file id {@code fileId}. */
    void pendingEdit(String fileId, dev.joao.skeptic.findings.edits.EditPayload payload) {
        FindingKey key = findings.findings(PR).stream()
                .filter(v -> v.fileId().map(Object::toString).equals(Optional.of(fileId)))
                .findFirst()
                .orElseThrow()
                .key();
        pending.add(new dev.joao.skeptic.findings.edits.PendingEdit(
                dev.joao.skeptic.findings.edits.EditId.of(ids.next()), PR, key, payload, "user", clock.instant()));
    }

    DraftFixture() {
        sync("head");
    }

    static String lines(String prefix, int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> prefix + i + "\n").collect(Collectors.joining());
    }

    private static RepoSpec spec() {
        Map<String, String> base = new LinkedHashMap<>();
        base.put(CALC, lines("calc", 10));
        base.put(HELPER, lines("helper", 5));
        base.put(OLD, lines("old", 4));
        base.put(GUIDE, lines("guide", 3));
        Map<String, String> head = new LinkedHashMap<>(base);
        head.put(CALC, lines("calc", 30).replace("calc9\n", "calc9 subtract\n"));
        head.put(USER, lines("user", 25));
        head.put(README, "readme");
        head.put(HELPER, lines("helper", 5).replace("helper1\n", "package helpers\n"));
        head.remove(OLD);
        head.put(LOGO, "png\0bytes");
        Map<String, String> head2 = new LinkedHashMap<>(head);
        head2.put(CALC, "top1\ntop2\n" + head.get(CALC));
        head2.put(USER, head.get(USER).replace("user10\n", "user10 edited\n"));
        return RepoSpec.builder()
                .commit("base", List.of(), base)
                .commit("head", List.of("base"), head)
                .commit("head2", List.of("head"), head2)
                .build();
    }

    CommitSha sha(String name) {
        return git.sha(name);
    }

    /** Records {@code head} as synced, the newest. */
    void sync(String head) {
        clock.advance(Duration.ofMinutes(1));
        CommitSha sha = sha(head);
        snapshots.save(new PrSnapshot(
                PR,
                "Add subtract",
                "author",
                "https://example.invalid/pull/101",
                "master",
                sha,
                sha("base"),
                sha("base"),
                clock.instant(),
                new PrContext(
                        PR,
                        "Add subtract",
                        "author",
                        "",
                        "OPEN",
                        "master",
                        sha("base"),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of())));
    }

    /** The fixture review file promoted for PR 101. */
    byte[] promote(String name) {
        try {
            byte[] bytes = Files.readAllBytes(REVIEW_FILES.resolve(name));
            reviewFiles.put(PR, bytes);
            return bytes;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    void promoteText(String text) {
        reviewFiles.put(PR, text.getBytes(StandardCharsets.UTF_8));
    }

    /** A finding of the store with a primary anchor at {@code lines} of {@code path} at {@code head}. */
    FindingKey finding(String fileId, FindingStatus status, String head, String path, int start, int end) {
        return findings.add(fileId, status, List.of(anchor(head, path, start, end)));
    }

    /** A finding of the store with no anchor. */
    FindingKey unanchored(String fileId, FindingStatus status) {
        return findings.add(fileId, status, List.of());
    }

    /** The store's findings for the initial review of PR 101, each at its {@code Where} at {@code head}. */
    void initialFindings() {
        finding("101-W1", FindingStatus.OPEN, "head", CALC, 9, 9);
        finding("101-W2", FindingStatus.OPEN, "head", USER, 5, 21);
        finding("101-S1", FindingStatus.OPEN, "head", USER, 5, 5);
        finding("101-S2", FindingStatus.OPEN, "head", README, 1, 1);
        finding("101-N1", FindingStatus.OPEN, "head", HELPER, 1, 1);
    }

    Anchor anchor(String head, String path, int start, int end) {
        CommitSha commit = sha(head);
        String text = new String(git.blob(commit, RepoPath.of(path)).orElseThrow(), StandardCharsets.UTF_8);
        List<String> all = List.of(text.split("\n", -1));
        String quoted = String.join("\n", all.subList(start - 1, end));
        return new Anchor(
                commit,
                RepoPath.of(path),
                Side.HEAD,
                LineRange.of(start, end),
                sha256(quoted),
                AnchorRole.PRIMARY,
                false);
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    ReviewDraft get() {
        return drafts.get(PR).orElseThrow();
    }

    /** The draft as the client would send it back unchanged. */
    static DraftInput input(ReviewDraft draft) {
        return new DraftInput(
                draft.pr(),
                draft.head(),
                draft.version(),
                draft.event(),
                draft.body(),
                draft.comments().stream().map(DraftFixture::input).toList());
    }

    static DraftInput.Comment input(DraftComment c) {
        return new DraftInput.Comment(c.id(), c.finding(), c.path(), c.side(), c.lines(), c.body(), c.posted());
    }

    static DraftInput.Comment comment(String id, String path, Side side, int start, int end, String body) {
        return new DraftInput.Comment(
                id, Optional.empty(), RepoPath.of(path), side, LineRange.of(start, end), body, false);
    }

    ReviewDraft saved(DraftInput input) {
        SaveResult result = drafts.save(input);
        if (!(result instanceof SaveResult.Saved saved)) {
            throw new AssertionError("not saved: " + result);
        }
        return saved.draft();
    }

    @Override
    public void close() {
        db.close();
    }

    /** The store's findings, given by hand. */
    final class Findings implements FindingQuery {
        private final Map<FindingKey, FindingView> views = new LinkedHashMap<>();

        synchronized FindingKey add(String fileId, FindingStatus status, List<Anchor> anchors) {
            FindingFileId id = FindingFileId.parse(fileId).orElseThrow();
            FindingKey key = FindingKey.of(ids.next());
            views.put(
                    key,
                    new FindingView(
                            key,
                            id.pr(),
                            Optional.of(id),
                            id.letter(),
                            "title of " + fileId,
                            Optional.of(Introduced.INTRODUCED),
                            FindingOrigin.FILE,
                            status,
                            anchors,
                            List.of()));
            return key;
        }

        synchronized void status(String fileId, FindingStatus status) {
            views.replaceAll((key, v) -> v.fileId().map(Object::toString).equals(Optional.of(fileId))
                    ? new FindingView(
                            v.key(),
                            v.pr(),
                            v.fileId(),
                            v.severity(),
                            v.title(),
                            v.introduced(),
                            v.origin(),
                            status,
                            v.anchors(),
                            v.flow())
                    : v);
        }

        @Override
        public synchronized List<FindingView> findings(PrNumber pr) {
            return new ArrayList<>(
                    views.values().stream().filter(v -> v.pr().equals(pr)).toList());
        }

        @Override
        public synchronized Optional<FindingView> finding(FindingKey key) {
            return Optional.ofNullable(views.get(key));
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
