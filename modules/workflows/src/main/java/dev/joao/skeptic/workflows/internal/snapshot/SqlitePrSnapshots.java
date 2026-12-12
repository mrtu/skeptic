package dev.joao.skeptic.workflows.internal.snapshot;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.pr.CiCheck;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.core.pr.ThreadComment;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * SQLite implementation of {@link PrSnapshots} (DESIGN §12).
 *
 * <p>Stores PR metadata in the {@code pr} table and per-head snapshots in {@code pr_head}.
 * The {@link PrContext} is serialised to JSON. A thread's side, commits, original line and outdated flag (FIX-37) are
 * null when absent, and rows written before them read as having none.
 */
public final class SqlitePrSnapshots implements PrSnapshots {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ObjectMapper objectMapper;

    public SqlitePrSnapshots(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public void save(PrSnapshot snapshot) {
        String contextJson = serialiseContext(snapshot.context());
        // Both rows or neither (W7): a failure between them must not update pr without pr_head
        tx.executeWithoutResult(status -> write(snapshot, contextJson));
    }

    private void write(PrSnapshot snapshot, String contextJson) {
        jdbc.update(
                """
                INSERT INTO pr (pr, title, author, url, base_ref)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(pr) DO UPDATE SET
                    title = excluded.title,
                    author = excluded.author,
                    url = excluded.url,
                    base_ref = excluded.base_ref
                """, snapshot.pr().value(), snapshot.title(), snapshot.author(), snapshot.url(), snapshot.baseRef());

        jdbc.update(
                """
                INSERT INTO pr_head (pr, head_sha, merge_base, base_tip, synced_at, synced_at_nanos, context_json)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(pr, head_sha) DO UPDATE SET
                    merge_base = excluded.merge_base,
                    base_tip = excluded.base_tip,
                    synced_at = excluded.synced_at,
                    synced_at_nanos = excluded.synced_at_nanos,
                    context_json = excluded.context_json
                """,
                snapshot.pr().value(),
                snapshot.head().hex(),
                snapshot.mergeBase().hex(),
                snapshot.baseTip().hex(),
                snapshot.syncedAt().toString(),
                epochNanos(snapshot.syncedAt()),
                contextJson);
    }

    @Override
    public Optional<PrSnapshot> latest(PrNumber pr) {
        List<PrSnapshot> snapshots = jdbc.query("""
                SELECT p.pr, p.title, p.author, p.url, p.base_ref,
                       h.head_sha, h.merge_base, h.base_tip, h.synced_at, h.context_json
                FROM pr p
                JOIN pr_head h ON p.pr = h.pr
                WHERE p.pr = ?
                ORDER BY h.synced_at_nanos DESC
                LIMIT 1
                """, this::mapSnapshot, pr.value());

        return snapshots.isEmpty() ? Optional.empty() : Optional.of(snapshots.get(0));
    }

    @Override
    public Optional<PrSnapshot> at(PrNumber pr, CommitSha head) {
        List<PrSnapshot> snapshots = jdbc.query("""
                SELECT p.pr, p.title, p.author, p.url, p.base_ref,
                       h.head_sha, h.merge_base, h.base_tip, h.synced_at, h.context_json
                FROM pr p
                JOIN pr_head h ON p.pr = h.pr
                WHERE p.pr = ? AND h.head_sha = ?
                """, this::mapSnapshot, pr.value(), head.hex());

        return snapshots.isEmpty() ? Optional.empty() : Optional.of(snapshots.get(0));
    }

    @Override
    public List<PrSnapshot> history(PrNumber pr) {
        return jdbc.query("""
                SELECT p.pr, p.title, p.author, p.url, p.base_ref,
                       h.head_sha, h.merge_base, h.base_tip, h.synced_at, h.context_json
                FROM pr p
                JOIN pr_head h ON p.pr = h.pr
                WHERE p.pr = ?
                ORDER BY h.synced_at_nanos DESC
                """, this::mapSnapshot, pr.value());
    }

    @Override
    public List<PrNumber> list() {
        return jdbc.query("SELECT DISTINCT pr FROM pr ORDER BY pr", (rs, rowNum) -> PrNumber.of(rs.getInt("pr")));
    }

    /** Nanoseconds since the epoch: a number orders where Instant.toString() text does not. */
    static long epochNanos(Instant instant) {
        return Math.addExact(Math.multiplyExact(instant.getEpochSecond(), 1_000_000_000L), instant.getNano());
    }

    private PrSnapshot mapSnapshot(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        int prValue = rs.getInt("pr");
        String url = rs.getString("url");
        String headSha = rs.getString("head_sha");
        String mergeBaseSha = rs.getString("merge_base");
        String baseTipSha = rs.getString("base_tip");
        String syncedAtStr = rs.getString("synced_at");
        String contextJson = rs.getString("context_json");

        PrNumber pr = PrNumber.of(prValue);
        CommitSha head = CommitSha.of(headSha);
        CommitSha mergeBase = CommitSha.of(mergeBaseSha);
        CommitSha baseTip = CommitSha.of(baseTipSha);
        Instant syncedAt = Instant.parse(syncedAtStr);
        PrContext context = deserialiseContext(contextJson);

        // title, author, baseRef come from the context, not the pr table which may be stale
        return new PrSnapshot(
                pr,
                context.title(),
                context.author(),
                url,
                context.baseRef(),
                head,
                mergeBase,
                baseTip,
                syncedAt,
                context);
    }

    private String serialiseContext(PrContext context) {
        try {
            var dto = new PrContextDto(
                    context.pr().value(),
                    context.title(),
                    context.author(),
                    context.body(),
                    context.state(),
                    context.baseRef(),
                    context.mergeBase().hex(),
                    context.stackParents().stream().map(PrNumber::value).toList(),
                    context.linearIds(),
                    context.ciChecks().stream()
                            .map(c -> new CiCheckDto(c.name(), c.status(), c.failingJobs(), c.logExcerpts()))
                            .toList(),
                    context.threads().stream()
                            .map(t -> new ReviewThreadDto(
                                    t.id(),
                                    t.path().map(Object::toString).orElse(null),
                                    t.line().orElse(null),
                                    t.resolved(),
                                    t.comments().stream()
                                            .map(c -> new ThreadCommentDto(
                                                    c.author(),
                                                    c.body(),
                                                    c.createdAt().toString()))
                                            .toList(),
                                    t.side().map(Side::name).orElse(null),
                                    t.commit().map(CommitSha::hex).orElse(null),
                                    t.originalCommit().map(CommitSha::hex).orElse(null),
                                    t.originalLine().orElse(null),
                                    t.outdated() ? Boolean.TRUE : null))
                            .toList());
            return objectMapper.writeValueAsString(dto);
        } catch (Exception e) {
            throw new InfrastructureException("failed to serialise PrContext", e);
        }
    }

    private PrContext deserialiseContext(String json) {
        try {
            var dto = objectMapper.readValue(json, PrContextDto.class);
            return new PrContext(
                    PrNumber.of(dto.pr),
                    dto.title,
                    dto.author,
                    dto.body,
                    dto.state,
                    dto.baseRef,
                    CommitSha.of(dto.mergeBase),
                    dto.stackParents.stream().map(PrNumber::of).toList(),
                    dto.linearIds,
                    dto.ciChecks.stream()
                            .map(c -> new CiCheck(c.name, c.status, c.failingJobs, c.logExcerpts))
                            .toList(),
                    dto.threads.stream()
                            .map(t -> new ReviewThread(
                                    t.id,
                                    Optional.ofNullable(t.path).map(dev.joao.skeptic.core.model.RepoPath::of),
                                    Optional.ofNullable(t.line),
                                    t.resolved,
                                    t.comments.stream()
                                            .map(c -> new ThreadComment(c.author, c.body, Instant.parse(c.createdAt)))
                                            .toList(),
                                    Optional.ofNullable(t.side).map(Side::valueOf),
                                    Optional.ofNullable(t.commit).map(CommitSha::of),
                                    Optional.ofNullable(t.originalCommit).map(CommitSha::of),
                                    Optional.ofNullable(t.originalLine),
                                    Boolean.TRUE.equals(t.outdated)))
                            .toList());
        } catch (Exception e) {
            throw new InfrastructureException("failed to deserialise PrContext", e);
        }
    }

    private record PrContextDto(
            int pr,
            String title,
            String author,
            String body,
            String state,
            String baseRef,
            String mergeBase,
            List<Integer> stackParents,
            List<String> linearIds,
            List<CiCheckDto> ciChecks,
            List<ReviewThreadDto> threads) {}

    private record CiCheckDto(String name, String status, List<String> failingJobs, List<String> logExcerpts) {}

    private record ReviewThreadDto(
            String id,
            @Nullable String path,
            @Nullable Integer line,
            boolean resolved,
            List<ThreadCommentDto> comments,
            @Nullable String side,
            @Nullable String commit,
            @Nullable String originalCommit,
            @Nullable Integer originalLine,
            @Nullable Boolean outdated) {}

    private record ThreadCommentDto(String author, String body, String createdAt) {}
}
