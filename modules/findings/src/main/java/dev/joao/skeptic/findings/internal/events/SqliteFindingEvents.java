package dev.joao.skeptic.findings.internal.events;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.events.FindingEvents;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** {@link FindingEvents} on {@code finding_event} (V12). */
public final class SqliteFindingEvents implements FindingEvents {
    private static final String COLUMNS =
            "id, finding_key, pr_number, seq, at, actor_kind, actor_id, operation, reason,"
                    + " head, before_json, after_json, refs_json, backfilled";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final EventScopes scopes;

    public SqliteFindingEvents(JdbcClient jdbc, TransactionTemplate tx, EventScopes scopes) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.scopes = scopes;
    }

    @Override
    public List<FindingEvent> of(FindingKey finding, Optional<String> before, int limit) {
        check(limit);
        sweep();
        var sql = jdbc.sql("SELECT " + COLUMNS + " FROM finding_event WHERE finding_key = ?"
                        + (before.isPresent() ? " AND id < ?" : "")
                        + " ORDER BY id DESC LIMIT ?")
                .param(finding.value());
        if (before.isPresent()) {
            sql = sql.param(before.get());
        }
        return sql.param(limit).query((rs, row) -> event(rs)).list();
    }

    @Override
    public List<FindingEvent> ofPr(PrNumber pr, Optional<String> before, int limit, Filter filter) {
        check(limit);
        sweep();
        List<Object> params = new ArrayList<>();
        StringBuilder where = new StringBuilder("pr_number = ?");
        params.add(pr.value());
        before.ifPresent(b -> {
            where.append(" AND id < ?");
            params.add(b);
        });
        if (!filter.actors().isEmpty()) {
            where.append(" AND actor_kind IN (")
                    .append(filter.actors().stream().map(a -> "?").collect(Collectors.joining(", ")))
                    .append(')');
            filter.actors().stream().map(Actor.Kind::name).sorted().forEach(params::add);
        }
        if (!filter.operations().isEmpty()) {
            where.append(" AND operation IN (")
                    .append(filter.operations().stream().map(o -> "?").collect(Collectors.joining(", ")))
                    .append(')');
            filter.operations().stream().map(EventOperation::name).sorted().forEach(params::add);
        }
        params.add(limit);
        return jdbc.sql("SELECT " + COLUMNS + " FROM finding_event WHERE " + where + " ORDER BY id DESC LIMIT ?")
                .params(params)
                .query((rs, row) -> event(rs))
                .list();
    }

    private static void check(int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be 1 to " + MAX_LIMIT + ": " + limit);
        }
    }

    /** Changes made outside any scope are shown, as unattributed, before they are read. */
    private void sweep() {
        tx.executeWithoutResult(status -> scopes.sweep());
    }

    private static FindingEvent event(ResultSet rs) throws SQLException {
        return new FindingEvent(
                rs.getString("id"),
                FindingKey.of(rs.getString("finding_key")),
                PrNumber.of(rs.getInt("pr_number")),
                rs.getInt("seq"),
                Instant.parse(rs.getString("at")),
                new Actor(
                        Actor.Kind.valueOf(rs.getString("actor_kind")), Optional.ofNullable(rs.getString("actor_id"))),
                EventOperation.valueOf(rs.getString("operation")),
                Optional.ofNullable(rs.getString("reason")),
                Optional.ofNullable(rs.getString("head")).map(CommitSha::of),
                Optional.ofNullable(rs.getString("before_json")).map(SnapshotJson::decode),
                Optional.ofNullable(rs.getString("after_json")).map(SnapshotJson::decode),
                RefsJson.decode(rs.getString("refs_json")),
                rs.getBoolean("backfilled"));
    }
}
