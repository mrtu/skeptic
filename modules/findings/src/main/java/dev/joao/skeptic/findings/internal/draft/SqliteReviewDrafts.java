package dev.joao.skeptic.findings.internal.draft;

import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.anchors.RemappedAnchor;
import dev.joao.skeptic.findings.draft.DraftAnchorState;
import dev.joao.skeptic.findings.draft.DraftComment;
import dev.joao.skeptic.findings.draft.DraftEvent;
import dev.joao.skeptic.findings.draft.DraftInput;
import dev.joao.skeptic.findings.draft.DraftOrigin;
import dev.joao.skeptic.findings.draft.GeneratedFrom;
import dev.joao.skeptic.findings.draft.PromotedReviews;
import dev.joao.skeptic.findings.draft.Regeneration;
import dev.joao.skeptic.findings.draft.ReviewDraft;
import dev.joao.skeptic.findings.draft.ReviewDrafts;
import dev.joao.skeptic.findings.draft.SaveResult;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The review drafts in SQLite ({@code review_draft}, V10). A PR's current draft is its row with the highest version.
 * Git, the review file and the findings are read before a write's transaction, which only checks the version and
 * writes, so the app's database connection is never held across {@code git diff}.
 */
public final class SqliteReviewDrafts implements ReviewDrafts {
    /** The most reasons a refused save lists, and the longest each may be: they can quote the input. */
    static final int ERRORS_MAX = 50;

    static final int ERROR_LENGTH_MAX = 300;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final PrSnapshots snapshots;
    private final FindingQuery findings;
    private final PromotedReviews reviews;
    private final AnchorService anchors;
    private final DraftLines lines;
    private final DraftGenerator generator;
    private final Clock clock;

    public SqliteReviewDrafts(
            JdbcClient jdbc,
            TransactionTemplate tx,
            PrSnapshots snapshots,
            FindingQuery findings,
            PromotedReviews reviews,
            AnchorService anchors,
            GitObjects git,
            DiffSource diffs,
            Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.snapshots = snapshots;
        this.findings = findings;
        this.reviews = reviews;
        this.anchors = anchors;
        this.lines = new DraftLines(git, diffs);
        this.generator = new DraftGenerator(anchors, lines);
        this.clock = clock;
    }

    @Override
    public Optional<ReviewDraft> get(PrNumber pr) {
        return snapshots.latest(pr).map(latest -> served(current(pr, latest), latest));
    }

    @Override
    public SaveResult save(DraftInput input) {
        PrNumber pr = input.pr();
        Optional<PrSnapshot> synced = snapshots.latest(pr);
        if (synced.isEmpty()) {
            return new SaveResult.NotSynced();
        }
        PrSnapshot latest = synced.get();
        StoredDraft current = current(pr, latest);
        if (input.version() != current.version()) {
            return new SaveResult.Conflict(served(current, latest));
        }
        Heads target;
        if (input.head().equals(current.head())) {
            target = current.heads();
        } else if (input.head().equals(latest.head())) {
            target = heads(latest);
        } else {
            return new SaveResult.Invalid(List.of(
                    "head " + input.head().hex() + " is neither the draft's head nor the PR's latest synced head"));
        }

        List<String> errors = new ArrayList<>();
        String body = DraftText.clean(input.body());
        if (DraftText.length(body) > TEXT_MAX) {
            errors.add("the body is " + DraftText.length(body) + " characters, over GitHub's " + TEXT_MAX);
        }
        if (input.comments().size() > COMMENTS_MAX) {
            errors.add(input.comments().size() + " comments, over GitHub's " + COMMENTS_MAX + " for one review");
        }
        Optional<StoredDraft.Generated> generated = current.generated();
        List<StoredDraft.Placed> placed = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        DraftLines.Reads reads = lines.at(target);
        for (DraftInput.Comment in : input.comments()) {
            String id = in.id();
            if (!COMMENT_ID.matcher(id).matches()) {
                errors.add("a comment id must match " + COMMENT_ID.pattern() + ": " + id);
                continue;
            }
            if (!ids.add(id)) {
                errors.add("comment " + id + " is there twice");
                continue;
            }
            String text = DraftText.clean(in.body());
            if (DraftText.length(text) > TEXT_MAX) {
                errors.add(
                        "comment " + id + " is " + DraftText.length(text) + " characters, over GitHub's " + TEXT_MAX);
            }
            if (in.finding().isPresent() && !findingOf(pr, in.finding().get())) {
                errors.add("comment " + id + ": PR " + pr.value() + " has no finding "
                        + in.finding().get());
            }
            switch (reads.check(in.path(), in.side(), in.lines())) {
                case DraftLines.Check.Refused refused -> errors.add("comment " + id + ": " + refused.reason());
                case DraftLines.Check.Located located -> {
                    StoredDraft.Comment comment = new StoredDraft.Comment(
                            id, in.finding(), in.path(), in.side(), in.lines(), text, located.quotedSha256());
                    placed.add(new StoredDraft.Placed(comment, origin(current, comment), in.posted()));
                }
            }
        }
        if (!errors.isEmpty()) {
            return new SaveResult.Invalid(capped(errors));
        }
        StoredDraft next = new StoredDraft(
                pr,
                target,
                current.version() + 1,
                input.event(),
                body,
                bodyOrigin(current, body),
                placed,
                generated,
                current.generatedFrom());
        if (!write(next, current.version())) {
            return new SaveResult.Conflict(served(read(pr).orElseThrow(), latest));
        }
        return new SaveResult.Saved(served(next, latest));
    }

    @Override
    public Regeneration regenerate(PrNumber pr, long version) {
        Optional<PrSnapshot> synced = snapshots.latest(pr);
        if (synced.isEmpty()) {
            return new Regeneration.NotSynced();
        }
        PrSnapshot latest = synced.get();
        StoredDraft current = current(pr, latest);
        if (version != current.version()) {
            return new Regeneration.Conflict(served(current, latest));
        }
        Optional<byte[]> bytes = reviews.read(pr);
        Optional<ReviewFile> file = bytes.flatMap(SqliteReviewDrafts::parse);
        if (bytes.isEmpty() || file.isEmpty()) {
            return new Regeneration.NoReview();
        }
        StoredDraft.Generated fresh = generator.generate(file.get(), findings.findings(pr), current.heads());
        List<String> changed = new ArrayList<>();

        String body = current.body();
        DraftOrigin bodyOrigin = current.bodyOrigin();
        boolean agentBody = bodyOrigin == DraftOrigin.AGENT || (bodyOrigin == DraftOrigin.HUMAN && body.isEmpty());
        if (agentBody) {
            if (!fresh.body().equals(body)) {
                changed.add("body");
            }
            body = fresh.body();
            bodyOrigin = DraftOrigin.AGENT;
        }

        DraftEvent event = current.event();
        DraftEvent generatedEvent =
                current.generated().map(StoredDraft.Generated::event).orElse(DraftEvent.COMMENT);
        if (event == generatedEvent && fresh.event() != event) {
            event = fresh.event();
            changed.add("event");
        }

        Set<String> present =
                current.comments().stream().map(StoredDraft.Placed::id).collect(Collectors.toSet());
        Set<String> generatedBefore = current.generated().stream()
                .flatMap(g -> g.comments().stream())
                .map(StoredDraft.Comment::id)
                .collect(Collectors.toSet());
        List<StoredDraft.Placed> comments = new ArrayList<>();
        for (StoredDraft.Placed placed : current.comments()) {
            if (placed.origin() != DraftOrigin.AGENT) {
                comments.add(placed);
                continue;
            }
            Optional<StoredDraft.Comment> rebuilt = fresh.comment(placed.id());
            if (rebuilt.isPresent()) {
                comments.add(new StoredDraft.Placed(rebuilt.get(), DraftOrigin.AGENT, placed.posted()));
                if (!rebuilt.get().sameAs(placed.comment())) {
                    changed.add(placed.id());
                }
            } else {
                changed.add(placed.id());
            }
        }
        for (StoredDraft.Comment comment : fresh.comments()) {
            // A comment generated before and missing now is one the user deleted: it stays deleted
            if (!present.contains(comment.id())
                    && !generatedBefore.contains(comment.id())
                    && comments.size() < COMMENTS_MAX) {
                comments.add(new StoredDraft.Placed(comment, DraftOrigin.AGENT, false));
                changed.add(comment.id());
            }
        }
        StoredDraft next = new StoredDraft(
                pr,
                current.heads(),
                current.version() + 1,
                event,
                body,
                bodyOrigin,
                comments,
                Optional.of(fresh),
                Optional.of(new GeneratedFrom(DraftLines.sha256(bytes.get()), clock.instant())));
        if (!write(next, current.version())) {
            return new Regeneration.Conflict(served(read(pr).orElseThrow(), latest));
        }
        return new Regeneration.Regenerated(served(next, latest), changed);
    }

    private boolean findingOf(PrNumber pr, FindingKey key) {
        return findings.finding(key).filter(f -> f.pr().equals(pr)).isPresent();
    }

    /** The body is the agent's while it is the generated text, else the user's change of it, or the user's own. */
    private static DraftOrigin bodyOrigin(StoredDraft current, String body) {
        Optional<String> generated = current.generated().map(StoredDraft.Generated::body);
        if (generated.isPresent() && generated.get().equals(body)) {
            return DraftOrigin.AGENT;
        }
        return current.bodyOrigin() == DraftOrigin.HUMAN || generated.isEmpty()
                ? DraftOrigin.HUMAN
                : DraftOrigin.EDITED;
    }

    /** A comment is the agent's while it is as generated, edited once it differs, and the user's when added. */
    private static DraftOrigin origin(StoredDraft current, StoredDraft.Comment comment) {
        boolean added = current.comments().stream()
                .anyMatch(p -> p.id().equals(comment.id()) && p.origin() == DraftOrigin.HUMAN);
        Optional<StoredDraft.Comment> generated = current.generated().flatMap(g -> g.comment(comment.id()));
        if (added || generated.isEmpty()) {
            return DraftOrigin.HUMAN;
        }
        return generated.get().sameAs(comment) ? DraftOrigin.AGENT : DraftOrigin.EDITED;
    }

    private static List<String> capped(List<String> errors) {
        return errors.stream()
                .limit(ERRORS_MAX)
                .map(e -> e.length() <= ERROR_LENGTH_MAX ? e : e.substring(0, ERROR_LENGTH_MAX) + "...")
                .toList();
    }

    /** The PR's draft, generated at the latest head and stored when it has none. */
    private StoredDraft current(PrNumber pr, PrSnapshot latest) {
        Optional<StoredDraft> stored = read(pr);
        if (stored.isPresent()) {
            return stored.get();
        }
        insertFirst(fresh(pr, heads(latest)));
        return read(pr).orElseThrow();
    }

    /** A first draft: generated when the PR has a review file that parses, else empty and the user's. */
    private StoredDraft fresh(PrNumber pr, Heads heads) {
        Optional<byte[]> bytes = reviews.read(pr);
        Optional<ReviewFile> file = bytes.flatMap(SqliteReviewDrafts::parse);
        if (bytes.isEmpty() || file.isEmpty()) {
            return new StoredDraft(
                    pr,
                    heads,
                    0,
                    DraftEvent.COMMENT,
                    "",
                    DraftOrigin.HUMAN,
                    List.of(),
                    Optional.empty(),
                    Optional.empty());
        }
        StoredDraft.Generated generated = generator.generate(file.get(), findings.findings(pr), heads);
        return new StoredDraft(
                pr,
                heads,
                0,
                generated.event(),
                generated.body(),
                DraftOrigin.AGENT,
                generated.comments().stream()
                        .map(c -> new StoredDraft.Placed(c, DraftOrigin.AGENT, false))
                        .toList(),
                Optional.of(generated),
                Optional.of(new GeneratedFrom(DraftLines.sha256(bytes.get()), clock.instant())));
    }

    /** The draft as served: outdated when a newer head was synced, each comment then with its state there. */
    private ReviewDraft served(StoredDraft draft, PrSnapshot latest) {
        boolean outdated = !draft.head().equals(latest.head());
        List<Optional<DraftAnchorState>> states;
        if (outdated) {
            List<Anchor> placed = draft.comments().stream()
                    .map(p -> anchor(draft.heads(), p.comment()))
                    .toList();
            states = anchors.remap(placed, heads(latest)).stream()
                    .map(SqliteReviewDrafts::state)
                    .map(Optional::of)
                    .toList();
        } else {
            states = draft.comments().stream()
                    .map(unused -> Optional.<DraftAnchorState>empty())
                    .toList();
        }
        List<DraftComment> comments = new ArrayList<>();
        for (int i = 0; i < draft.comments().size(); i++) {
            StoredDraft.Placed placed = draft.comments().get(i);
            StoredDraft.Comment c = placed.comment();
            comments.add(new DraftComment(
                    c.id(),
                    c.finding(),
                    c.path(),
                    c.side(),
                    c.lines(),
                    c.body(),
                    placed.origin(),
                    states.get(i),
                    placed.posted()));
        }
        return new ReviewDraft(
                draft.pr(),
                draft.head(),
                draft.version(),
                draft.event(),
                draft.body(),
                draft.bodyOrigin(),
                comments,
                draft.generatedFrom(),
                outdated);
    }

    private static Anchor anchor(Heads heads, StoredDraft.Comment comment) {
        CommitSha commit = comment.side() == Side.HEAD ? heads.head() : heads.mergeBase();
        return new Anchor(
                commit,
                comment.path(),
                comment.side(),
                comment.lines(),
                comment.quotedSha256(),
                AnchorRole.PRIMARY,
                false);
    }

    private static DraftAnchorState state(RemappedAnchor remapped) {
        return switch (remapped.status()) {
            case MAPPED -> DraftAnchorState.UNCHANGED;
            case MOVED -> DraftAnchorState.MOVED;
            case LOST -> DraftAnchorState.LOST;
        };
    }

    private static Heads heads(PrSnapshot snapshot) {
        return new Heads(snapshot.head(), snapshot.mergeBase());
    }

    // ------------------------------------------------------------------ rows

    private Optional<StoredDraft> read(PrNumber pr) {
        return jdbc.sql("""
                        SELECT * FROM review_draft WHERE pr_number = ?
                        ORDER BY version DESC, updated_at DESC LIMIT 1
                        """)
                .param(pr.value())
                .query((rs, row) -> {
                    String generated = rs.getString("generated_json");
                    String sha = rs.getString("generated_sha256");
                    String at = rs.getString("generated_at");
                    return new StoredDraft(
                            pr,
                            new Heads(CommitSha.of(rs.getString("head")), CommitSha.of(rs.getString("merge_base"))),
                            rs.getLong("version"),
                            DraftEvent.valueOf(rs.getString("event")),
                            rs.getString("body"),
                            DraftOrigin.valueOf(rs.getString("body_origin")),
                            DraftJson.comments(rs.getString("comments_json")),
                            Optional.ofNullable(generated).map(DraftJson::generated),
                            sha == null || at == null
                                    ? Optional.empty()
                                    : Optional.of(new GeneratedFrom(sha, Instant.parse(at))));
                })
                .optional();
    }

    /** Stores the PR's first draft, unless a concurrent first read stored one already. */
    private void insertFirst(StoredDraft draft) {
        bind(jdbc.sql("""
                                INSERT INTO review_draft (pr_number, head, merge_base, version, event, body,
                                    body_origin, comments_json, generated_json, generated_sha256, generated_at,
                                    updated_at)
                                SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
                                WHERE NOT EXISTS (SELECT 1 FROM review_draft WHERE pr_number = ?)
                                """), draft).param(draft.pr().value()).update();
    }

    /** Writes {@code draft} when the PR's current version is still {@code expected}, in one transaction. */
    private boolean write(StoredDraft draft, long expected) {
        Boolean written = tx.execute(status -> {
            Optional<Long> now = jdbc.sql("SELECT MAX(version) FROM review_draft WHERE pr_number = ?")
                    .param(draft.pr().value())
                    .query(Long.class)
                    .optional();
            if (now.isEmpty() || now.get() != expected) {
                return false;
            }
            bind(jdbc.sql("""
                                    INSERT OR REPLACE INTO review_draft (pr_number, head, merge_base, version, event,
                                        body, body_origin, comments_json, generated_json, generated_sha256,
                                        generated_at, updated_at)
                                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                    """), draft).update();
            return true;
        });
        return Boolean.TRUE.equals(written);
    }

    /** Binds the twelve columns of a row, in the order of the inserts. */
    private JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, StoredDraft draft) {
        return spec.param(draft.pr().value())
                .param(draft.head().hex())
                .param(draft.heads().mergeBase().hex())
                .param(draft.version())
                .param(draft.event().name())
                .param(draft.body())
                .param(draft.bodyOrigin().name())
                .param(DraftJson.comments(draft.comments()))
                .param(draft.generated().map(DraftJson::generated).orElse(null))
                .param(draft.generatedFrom().map(GeneratedFrom::sha256).orElse(null))
                .param(draft.generatedFrom().map(g -> g.at().toString()).orElse(null))
                .param(clock.instant().toString());
    }

    /** The review file parsed, when it parses at all. A file the linter fails still gives a draft. */
    private static Optional<ReviewFile> parse(byte[] bytes) {
        return ReviewFileParser.create().parse(bytes).file();
    }
}
