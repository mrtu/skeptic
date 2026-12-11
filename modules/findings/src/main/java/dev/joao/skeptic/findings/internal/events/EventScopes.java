package dev.joao.skeptic.findings.internal.events;

import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.events.FindingSnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Opens and closes {@link EventScope}s, and folds the changes the V12 triggers captured into {@code finding_event}s
 * (finding-threads §4.1). Every public method of the module that changes a finding runs its writes in {@link #within},
 * inside its own transaction, so its events commit or roll back with the change.
 *
 * <p>A change made outside any scope is captured all the same, with no scope: the next scope to close, or the next
 * read of the log, folds it into an {@link Actor.Kind#UNATTRIBUTED} event and logs a warning. It is never lost and
 * never blocks the change.
 */
public final class EventScopes {
    private static final Logger LOG = LoggerFactory.getLogger(EventScopes.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The columns that identify a row of each watched table, so a row's first and last state can be compared. */
    private static final Map<String, List<String>> IDENTITY = Map.of(
            "finding", List.of("key"),
            "finding_anchor", List.of("finding_key", "position"),
            "finding_flow", List.of("finding_key", "position"),
            "pending_edit", List.of("id"),
            "disposition", List.of("file_id", "job_id"),
            "finding_submission", List.of("job_id", "file_id"));

    /** The operations whose event of a finding that only moved or lost its primary anchor says so. */
    private static final Set<EventOperation> CARRIES = Set.of(EventOperation.MERGED, EventOperation.CARRIED_FORWARD);

    private final JdbcClient jdbc;
    private final UlidGenerator ids;

    public EventScopes(JdbcClient jdbc, UlidGenerator ids) {
        this.jdbc = jdbc;
        this.ids = ids;
    }

    /**
     * Runs {@code work} in a scope that attributes every change it makes to {@code spec}, then folds them into events.
     * Must run inside the caller's transaction: the scope row, the changes and the events commit or roll back with
     * the work. A scope opened inside another attributes its own changes, then hands back to the outer one.
     */
    public <T> T within(EventSpec spec, Function<EventScope, T> work) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("an event scope needs the transaction of the change it records");
        }
        long id = jdbc.sql("""
                        INSERT INTO finding_event_scope (actor_kind, actor_id, operation) VALUES (?, ?, ?)
                        RETURNING id
                        """)
                .param(spec.actor().kind().name())
                .param(spec.actor().id().orElse(null))
                .param(spec.operation().name())
                .query(Long.class)
                .single();
        EventScope scope = new EventScope(id, spec);
        T result;
        try {
            result = work.apply(scope);
        } catch (RuntimeException | Error e) {
            abandon(id);
            throw e;
        }
        close(scope);
        return result;
    }

    /**
     * Folds every change made outside a scope into {@link Actor.Kind#UNATTRIBUTED} events. Runs in the caller's
     * transaction.
     *
     * @return the events written
     */
    public int sweep() {
        List<Change> orphans = changes(OptionalInt.empty());
        if (orphans.isEmpty()) {
            return 0;
        }
        EventScope unattributed = new EventScope(-1, EventSpec.of(Actor.unattributed(), EventOperation.CHANGED));
        int written = fold(unattributed, orphans);
        long last = orphans.getLast().seq();
        jdbc.sql("DELETE FROM finding_change WHERE scope_id IS NULL AND seq <= ?")
                .param(last)
                .update();
        if (written > 0) {
            LOG.warn(
                    "{} change(s) to {} finding(s) were made outside any recorded operation, kept as UNATTRIBUTED"
                            + " events: {}",
                    orphans.size(),
                    written,
                    orphans.stream()
                            .map(c -> c.table() + " " + c.op())
                            .distinct()
                            .toList());
        }
        return written;
    }

    private void close(EventScope scope) {
        fold(scope, changes(OptionalInt.of((int) scope.id())));
        jdbc.sql("DELETE FROM finding_change WHERE scope_id = ?")
                .param(scope.id())
                .update();
        jdbc.sql("DELETE FROM finding_event_scope WHERE id = ?")
                .param(scope.id())
                .update();
        sweep();
    }

    /**
     * The work failed: its changes, if the transaction goes on regardless, are no one's, and the scope is closed so it
     * attributes nothing more. Best effort, the failure itself is what the caller sees.
     */
    private void abandon(long id) {
        try {
            jdbc.sql("UPDATE finding_change SET scope_id = NULL WHERE scope_id = ?")
                    .param(id)
                    .update();
            jdbc.sql("DELETE FROM finding_event_scope WHERE id = ?").param(id).update();
        } catch (RuntimeException ignored) {
            // The transaction is most likely rolling back, which undoes the scope with everything else
        }
    }

    /** One captured row change. */
    private record Change(
            long seq,
            String table,
            Optional<FindingKey> finding,
            String op,
            Optional<JsonNode> old,
            Optional<JsonNode> now) {
        JsonNode row() {
            return now.or(() -> old).orElseThrow();
        }
    }

    private List<Change> changes(OptionalInt scope) {
        String where = scope.isPresent() ? "scope_id = ?" : "scope_id IS NULL";
        var sql = jdbc.sql("SELECT seq, table_name, finding_key, op, old_json, new_json FROM finding_change WHERE "
                + where + " ORDER BY seq");
        if (scope.isPresent()) {
            sql = sql.param(scope.getAsInt());
        }
        return sql.query((rs, row) -> new Change(
                        rs.getLong("seq"),
                        rs.getString("table_name"),
                        Optional.ofNullable(rs.getString("finding_key"))
                                .filter(Ulid::isValid)
                                .map(FindingKey::of),
                        rs.getString("op"),
                        json(rs.getString("old_json")),
                        json(rs.getString("new_json"))))
                .list();
    }

    private static Optional<JsonNode> json(@Nullable String text) {
        return text == null ? Optional.empty() : Optional.of(JSON.readTree(text));
    }

    /** One {@code finding_event} per finding the changes changed. Changes that leave every row as it was write none. */
    private int fold(EventScope scope, List<Change> changes) {
        Map<FindingKey, List<Change>> byFinding = new LinkedHashMap<>();
        for (Change c : changes) {
            c.finding()
                    .ifPresent(key -> byFinding
                            .computeIfAbsent(key, k -> new ArrayList<>())
                            .add(c));
        }
        int written = 0;
        for (Map.Entry<FindingKey, List<Change>> e : byFinding.entrySet()) {
            if (write(scope, e.getKey(), e.getValue())) {
                written++;
            }
        }
        return written;
    }

    /** A row's state when the scope opened and when it closed, either absent. */
    private record Net(String table, Optional<JsonNode> first, Optional<JsonNode> last) {
        boolean changed() {
            return !first.equals(last);
        }
    }

    private boolean write(EventScope scope, FindingKey key, List<Change> changes) {
        Map<String, Net> net = new LinkedHashMap<>();
        for (Change c : changes) {
            String identity = c.table() + "|" + identity(c.table(), c.row());
            Net earlier = net.get(identity);
            net.put(identity, new Net(c.table(), earlier == null ? c.old() : earlier.first(), c.now()));
        }
        if (net.values().stream().noneMatch(Net::changed)) {
            return false;
        }
        Optional<JsonNode> findingNow = findingRow(key);
        List<JsonNode> anchorsNow = anchorRows(key);
        List<String> pendingNow = pendingIds(key);
        Optional<FindingSnapshot> after = SnapshotJson.of(findingNow, anchorsNow, Optional.of(editIds(pendingNow)));
        Optional<FindingSnapshot> before = SnapshotJson.of(
                earlier(findingNow, "finding", net),
                anchorsBefore(anchorsNow, net),
                Optional.of(editIds(pendingBefore(pendingNow, net))));
        Optional<Integer> pr = findingNow
                .or(() -> earlier(findingNow, "finding", net))
                .map(row -> row.path("pr_number").asInt())
                .or(() -> prFrom(changes));
        if (pr.isEmpty()) {
            LOG.warn("a change to finding {} names no PR, so no event was written for it", key.value());
            return false;
        }

        EventSpec spec = scope.spec();
        Optional<EventScope.Note> note = scope.noteOf(key);
        EventOperation operation =
                note.flatMap(EventScope.Note::operation).orElseGet(() -> operation(spec, before, after));
        Optional<String> reason = note.flatMap(EventScope.Note::reason).or(spec::reason);
        EventRefs refs = note.map(n -> spec.refs().over(n.refs())).orElse(spec.refs());
        insert(new Row(
                key,
                pr.get(),
                spec.actor(),
                operation,
                reason,
                spec.head(),
                before,
                after,
                refs,
                false,
                Optional.empty()));
        return true;
    }

    /**
     * The operation of a finding's event when the method said nothing of it: a creation is {@code CREATED}, a merge or
     * carry that only moved or lost the primary anchor {@code REANCHORED}, an export that gave the finding its id
     * {@code ID_ASSIGNED}, anything else the scope's.
     */
    static EventOperation operation(EventSpec spec, Optional<FindingSnapshot> before, Optional<FindingSnapshot> after) {
        EventOperation op = spec.operation();
        if (spec.actor().kind() == Actor.Kind.UNATTRIBUTED) {
            return op;
        }
        if (before.isEmpty() && after.isPresent()) {
            return EventOperation.CREATED;
        }
        if (before.isPresent() && after.isPresent()) {
            FindingSnapshot b = before.get();
            FindingSnapshot a = after.get();
            if (CARRIES.contains(op) && !b.anchor().equals(a.anchor()) && b.sameButAnchor(a)) {
                return EventOperation.REANCHORED;
            }
            if (op == EventOperation.EXPORTED
                    && b.fileId().isEmpty()
                    && a.fileId().isPresent()) {
                return EventOperation.ID_ASSIGNED;
            }
        }
        return op;
    }

    static String identity(String table, JsonNode row) {
        List<String> columns = IDENTITY.get(table);
        if (columns == null) {
            return row.has("id") ? row.get("id").asString() : row.toString();
        }
        StringBuilder out = new StringBuilder();
        for (String column : columns) {
            out.append(row.path(column).asString("")).append('|');
        }
        return out.toString();
    }

    /** The row of {@code table} for the finding as it was when the scope opened. */
    private static Optional<JsonNode> earlier(Optional<JsonNode> now, String table, Map<String, Net> net) {
        for (Net n : net.values()) {
            if (n.table().equals(table)) {
                return n.first();
            }
        }
        return now;
    }

    /** The ids of the finding's pending edits now, oldest first. */
    private List<String> pendingIds(FindingKey key) {
        return jdbc.sql("SELECT id FROM pending_edit WHERE finding_key = ? AND state = 'PENDING' ORDER BY id")
                .param(key.value())
                .query(String.class)
                .list();
    }

    /** The finding's pending edits as they were when the scope opened: each changed row's first state decides. */
    private static List<String> pendingBefore(List<String> now, Map<String, Net> net) {
        java.util.TreeSet<String> ids = new java.util.TreeSet<>(now);
        net.forEach((identity, n) -> {
            if (n.table().equals("pending_edit")) {
                // identity() ends each column with a bar: "pending_edit|<id>|"
                String id = identity.substring("pending_edit|".length(), identity.length() - 1);
                boolean pending = n.first()
                        .map(row -> "PENDING".equals(row.path("state").asString("")))
                        .orElse(false);
                if (pending) {
                    ids.add(id);
                } else {
                    ids.remove(id);
                }
            }
        });
        return List.copyOf(ids);
    }

    private static List<EditId> editIds(List<String> ids) {
        return ids.stream().filter(Ulid::isValid).map(EditId::of).toList();
    }

    /** The finding's anchors as they were when the scope opened: the current rows with every change undone. */
    private static List<JsonNode> anchorsBefore(List<JsonNode> now, Map<String, Net> net) {
        Map<String, JsonNode> byPosition = new LinkedHashMap<>();
        now.forEach(a -> byPosition.put(identity("finding_anchor", a), a));
        net.forEach((identity, n) -> {
            if (n.table().equals("finding_anchor")) {
                String id = identity.substring("finding_anchor|".length());
                n.first().ifPresentOrElse(row -> byPosition.put(id, row), () -> byPosition.remove(id));
            }
        });
        return List.copyOf(byPosition.values());
    }

    private static Optional<Integer> prFrom(List<Change> changes) {
        for (Change c : changes) {
            JsonNode row = c.row();
            if (row.has("pr_number") && !row.get("pr_number").isNull()) {
                return Optional.of(row.get("pr_number").asInt());
            }
            Optional<FindingFileId> id = SnapshotJson.text(row, "file_id").flatMap(FindingFileId::parse);
            if (id.isPresent()) {
                return Optional.of(id.get().pr().value());
            }
        }
        return Optional.empty();
    }

    private Optional<JsonNode> findingRow(FindingKey key) {
        return jdbc.sql("SELECT * FROM finding WHERE key = ?")
                .param(key.value())
                .query((rs, row) -> rowNode(rs))
                .optional();
    }

    private List<JsonNode> anchorRows(FindingKey key) {
        return jdbc.sql("SELECT * FROM finding_anchor WHERE finding_key = ? ORDER BY position")
                .param(key.value())
                .query((rs, row) -> rowNode(rs))
                .list();
    }

    static JsonNode rowNode(java.sql.ResultSet rs) throws java.sql.SQLException {
        ObjectNode node = JSON.createObjectNode();
        var meta = rs.getMetaData();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            Object value = rs.getObject(i);
            String name = meta.getColumnLabel(i);
            switch (value) {
                case null -> node.putNull(name);
                case Integer n -> node.put(name, n);
                case Long n -> node.put(name, n);
                case Number n -> node.put(name, n.doubleValue());
                default -> node.put(name, value.toString());
            }
        }
        return node;
    }

    /** One event as stored. */
    record Row(
            FindingKey finding,
            int pr,
            Actor actor,
            EventOperation operation,
            Optional<String> reason,
            Optional<CommitSha> head,
            Optional<FindingSnapshot> before,
            Optional<FindingSnapshot> after,
            EventRefs refs,
            boolean backfilled,
            Optional<String> backfillKey) {}

    /**
     * Writes the event with a new id, at the time the id encodes, as the finding's next. Each class of the module has a
     * generator of its own, so an id is raised above the newest event's when it would sort before it: the log reads
     * newest first by id.
     */
    void insert(Row row) {
        String id = ids.next();
        String newest = jdbc.sql("SELECT MAX(id) FROM finding_event")
                .query((rs, n) -> Optional.ofNullable(rs.getString(1)))
                .single()
                .orElse("");
        insert(row, id.compareTo(newest) > 0 ? id : after(newest));
    }

    private static final String CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    /** The ULID right after {@code id}: its random part plus one, so it has the same time. */
    static String after(String id) {
        char[] out = id.toCharArray();
        for (int i = out.length - 1; i >= 0; i--) {
            int digit = CROCKFORD.indexOf(out[i]);
            if (digit < CROCKFORD.length() - 1) {
                out[i] = CROCKFORD.charAt(digit + 1);
                return new String(out);
            }
            out[i] = CROCKFORD.charAt(0);
        }
        throw new IllegalStateException("no ULID after " + id);
    }

    void insert(Row row, String id) {
        jdbc.sql("""
                        INSERT INTO finding_event (id, finding_key, pr_number, seq, at, actor_kind, actor_id, operation,
                            reason, head, before_json, after_json, refs_json, backfilled, backfill_key)
                        VALUES (?, ?, ?, (SELECT COALESCE(MAX(seq), 0) + 1 FROM finding_event WHERE finding_key = ?),
                            ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .param(id)
                .param(row.finding().value())
                .param(row.pr())
                .param(row.finding().value())
                .param(Ulid.timestamp(id).toString())
                .param(row.actor().kind().name())
                .param(row.actor().id().orElse(null))
                .param(row.operation().name())
                .param(row.reason().orElse(null))
                .param(row.head().map(CommitSha::hex).orElse(null))
                .param(row.before().map(SnapshotJson::encode).orElse(null))
                .param(row.after().map(SnapshotJson::encode).orElse(null))
                .param(RefsJson.encode(row.refs()))
                .param(row.backfilled())
                .param(row.backfillKey().orElse(null))
                .update();
    }
}
