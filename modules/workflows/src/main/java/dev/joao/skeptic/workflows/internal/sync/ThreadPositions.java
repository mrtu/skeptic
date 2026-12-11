package dev.joao.skeptic.workflows.internal.sync;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.workflows.annotation.ThreadPosition;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Where GitHub has each review thread of a synced head ({@code docs/design/code-refs-and-annotations.md} §3.5): whether
 * GitHub marks it outdated, and its commit and side when {@code pr_context.sh} prints them. The snapshot's
 * {@code ReviewThread} keeps neither, but sync keeps the script's whole JSON as its {@code recording} stage's payload,
 * beside the head its {@code refs} stage pinned, so the positions are read from there, by the same positional ids
 * {@link SnapshotParser} gives the threads.
 *
 * <p>{@code pr_context.sh} prints {@code outdated} today, and its {@code line} falls back to GitHub's original line for
 * an outdated thread. It prints no commit or side yet: they are read once it prints {@code commit} or
 * {@code original_commit} (40 hex digits) and {@code side} ({@code RIGHT} for the head, {@code LEFT} for the base, as
 * GitHub's {@code diffSide}).
 */
public final class ThreadPositions {

    /** The most sync jobs of a PR looked through for a head's recording. */
    static final int SYNCS_READ = 50;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final JdbcClient jdbc;

    public ThreadPositions(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    /**
     * The positions in {@code pr_context.sh --json} output, one per {@code review_threads[]} item in order, with the
     * ids {@code SnapshotParser} gives the same threads. Output that is not JSON, or has no threads, has none.
     */
    public static List<ThreadPosition> parse(String json) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JacksonException e) {
            return List.of();
        }
        if (root == null || !root.isObject()) {
            return List.of();
        }
        List<ThreadPosition> positions = new ArrayList<>();
        int index = 0;
        for (JsonNode thread : root.path("review_threads")) {
            index++;
            Optional<CommitSha> commit = sha(thread.path("commit")).or(() -> sha(thread.path("original_commit")));
            Optional<Side> side =
                    switch (thread.path("side").isString() ? thread.path("side").asString() : "") {
                        case "RIGHT" -> Optional.of(Side.HEAD);
                        case "LEFT" -> Optional.of(Side.BASE);
                        default -> Optional.empty();
                    };
            positions.add(new ThreadPosition(
                    "thread-" + index, thread.path("outdated").asBoolean(false), commit, side));
        }
        return positions;
    }

    /**
     * The positions of a synced head, by thread id, from the newest sync job of the PR that pinned it and recorded
     * the script's output. Empty when no such job is found among the PR's last {@value #SYNCS_READ} syncs.
     */
    public Map<String, ThreadPosition> of(PrNumber pr, CommitSha head) {
        List<Recording> recordings = jdbc.sql("""
                        SELECT r.payload_json AS refs, c.payload_json AS recording
                        FROM job j
                        JOIN stage_result r ON r.job_id = j.id AND r.stage = 'refs'
                        JOIN stage_result c ON c.job_id = j.id AND c.stage = 'recording'
                        WHERE j.type = 'SYNC' AND j.pr_number = ?
                          AND r.payload_json IS NOT NULL AND c.payload_json IS NOT NULL
                        ORDER BY j.id DESC
                        LIMIT ?
                        """)
                .param(pr.value())
                .param(SYNCS_READ)
                .query((rs, row) -> new Recording(rs.getString("refs"), rs.getString("recording")))
                .list();
        return recordings.stream()
                .filter(r -> pinned(r.refs()).filter(head::equals).isPresent())
                .findFirst()
                .map(r -> parse(r.recording()).stream()
                        .collect(Collectors.toUnmodifiableMap(ThreadPosition::threadId, p -> p)))
                .orElse(Map.of());
    }

    private record Recording(String refs, String recording) {}

    /** The head a {@code refs} stage pinned, empty for a payload that names none or is not one. */
    private static Optional<CommitSha> pinned(String refs) {
        try {
            SyncParams params = SyncParams.parse(refs);
            CommitSha head = params.head();
            return head == null ? Optional.empty() : Optional.of(head);
        } catch (InfrastructureException e) {
            return Optional.empty();
        }
    }

    private static Optional<CommitSha> sha(JsonNode node) {
        if (!node.isString() || !node.asString().matches("[0-9a-f]{40}")) {
            return Optional.empty();
        }
        return Optional.of(CommitSha.of(node.asString()));
    }
}
