package dev.joao.skeptic.findings.internal.events;

import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.events.FindingSnapshot;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/**
 * Folds the records kept before history was into {@code BACKFILLED} events (finding-threads §4.1): each finding's first
 * submission or merge, each pending edit's creation and closing, each merged disposition. {@code before} is unknown, so
 * empty. Each event names the record it came from ({@code finding_event.backfill_key}), so a second run writes nothing.
 * Run by the {@code V13} Java migration, in its transaction.
 */
public final class EventBackfill {
    /** Said by every backfilled event, so the timeline can say where it came from. */
    public static final String REASON = "from records kept before history was";

    private static final int REASON_MAX = 2_000;

    private EventBackfill() {}

    /** One event to write, with the time it happened. */
    private record Pending(Instant at, String key, EventScopes.Row row) {}

    /**
     * Writes the events not written yet.
     *
     * @param clock the clock the event ids are made with
     * @return the events written
     */
    public static int run(JdbcClient jdbc, Clock clock) {
        EventScopes writer = new EventScopes(jdbc, new UlidGenerator(clock));
        List<JsonNode> findings = jdbc.sql("SELECT * FROM finding ORDER BY key")
                .query((rs, row) -> EventScopes.rowNode(rs))
                .list();
        int written = 0;
        for (JsonNode finding : findings) {
            FindingKey key = FindingKey.of(finding.get("key").asString());
            int pr = finding.get("pr_number").asInt();
            List<Pending> events = new ArrayList<>();
            created(jdbc, finding, key, pr).ifPresent(events::add);
            events.addAll(edits(jdbc, key, pr));
            events.addAll(dispositions(jdbc, finding, key, pr));
            events.sort(Comparator.comparing(Pending::at));
            // One generator per finding, at each event's time: ids of events of the same moment keep their order
            At at = new At();
            UlidGenerator eventIds = new UlidGenerator(at);
            for (Pending p : events) {
                boolean known = jdbc.sql("SELECT COUNT(*) FROM finding_event WHERE backfill_key = ?")
                                .param(p.key())
                                .query(Integer.class)
                                .single()
                        > 0;
                if (!known) {
                    EventScopes.Row r = p.row();
                    writer.insert(
                            new EventScopes.Row(
                                    r.finding(),
                                    r.pr(),
                                    r.actor(),
                                    r.operation(),
                                    r.reason(),
                                    r.head(),
                                    r.before(),
                                    r.after(),
                                    r.refs(),
                                    true,
                                    Optional.of(p.key())),
                            at.next(p.at(), eventIds));
                    written++;
                }
            }
        }
        return written;
    }

    /**
     * The finding's first submission or merge, with the finding as it is now: the only state known. A finding the user
     * added is created by its {@code ADD} edit, below.
     */
    private static Optional<Pending> created(JdbcClient jdbc, JsonNode finding, FindingKey key, int pr) {
        if ("HUMAN".equals(finding.path("origin").asString())) {
            return Optional.empty();
        }
        Optional<JobId> submitted = jdbc.sql("SELECT MIN(job_id) FROM finding_submission WHERE finding_key = ?")
                .param(key.value())
                .query((rs, row) -> job(rs.getString(1)))
                .single();
        Optional<JobId> disposed = SnapshotJson.text(finding, "file_id")
                .flatMap(id -> jdbc.sql("SELECT MIN(job_id) FROM disposition WHERE file_id = ? AND merged = 1")
                        .param(id)
                        .query((rs, row) -> job(rs.getString(1)))
                        .single());
        Optional<JobId> first = submitted.or(() -> disposed);
        Actor actor = first.map(Actor::reviewJob).orElseGet(Actor::system);
        // A submitted finding is created by its first submission. Any other is dated by its key, a ULID made when the
        // row was: its first merged disposition can be a later job's, and the migration's clock is later still (T1-3)
        Instant at = submitted.map(j -> Ulid.timestamp(j.value())).orElseGet(() -> Ulid.timestamp(key.value()));
        List<JsonNode> anchors = jdbc.sql("SELECT * FROM finding_anchor WHERE finding_key = ? ORDER BY position")
                .param(key.value())
                .query((rs, row) -> EventScopes.rowNode(rs))
                .list();
        Optional<FindingSnapshot> now = SnapshotJson.of(Optional.of(finding), anchors);
        return Optional.of(new Pending(
                at,
                "created:" + key.value(),
                row(
                        key,
                        pr,
                        actor,
                        EventOperation.CREATED,
                        REASON + ": the finding as it is now",
                        Optional.empty(),
                        now,
                        first.map(EventRefs::job).orElse(EventRefs.none()))));
    }

    private static List<Pending> edits(JdbcClient jdbc, FindingKey key, int pr) {
        List<Pending> out = new ArrayList<>();
        jdbc.sql("""
                        SELECT id, kind, created_by, created_at, state, exported_by_job, closed_by, closed_at,
                            closed_reason
                        FROM pending_edit WHERE finding_key = ? ORDER BY id
                        """)
                .param(key.value())
                .query((rs, row) -> EventScopes.rowNode(rs))
                .list()
                .forEach(e -> {
                    EditId id = EditId.of(e.get("id").asString());
                    EventRefs refs = EventRefs.edit(id);
                    boolean add = "ADD".equals(e.path("kind").asString());
                    out.add(new Pending(
                            Instant.parse(e.get("created_at").asString()),
                            "edit:" + id + ":made",
                            row(
                                    key,
                                    pr,
                                    user(SnapshotJson.text(e, "created_by")),
                                    add ? EventOperation.CREATED : EventOperation.EDIT_MADE,
                                    REASON,
                                    Optional.empty(),
                                    Optional.empty(),
                                    refs)));
                    Optional<Instant> closedAt =
                            SnapshotJson.text(e, "closed_at").map(Instant::parse);
                    String state = e.path("state").asString();
                    if (closedAt.isEmpty() || state.equals("PENDING")) {
                        return;
                    }
                    Optional<String> closedBy = SnapshotJson.text(e, "closed_by");
                    Optional<String> lapse = SnapshotJson.text(e, "closed_reason");
                    Optional<JobId> exporter = SnapshotJson.text(e, "exported_by_job")
                            .or(() -> closedBy)
                            .flatMap(EventBackfill::job);
                    EventOperation op;
                    Actor actor;
                    String reason = REASON;
                    switch (state) {
                        case "EXPORTED" -> {
                            op = EventOperation.EXPORTED;
                            actor = exporter.map(Actor::exportJob).orElseGet(Actor::system);
                        }
                        case "UNDONE" -> {
                            op = EventOperation.EDIT_UNDONE;
                            actor = user(closedBy);
                        }
                        default -> {
                            if (lapse.isPresent()) {
                                op = EventOperation.LAPSED;
                                actor = exporter.map(Actor::exportJob).orElseGet(Actor::system);
                                reason = REASON + ": " + lapse.get();
                            } else {
                                op = EventOperation.EDIT_REPLACED;
                                actor = user(closedBy);
                            }
                        }
                    }
                    EventRefs closed = exporter.filter(j -> op != EventOperation.EDIT_UNDONE)
                            .map(refs::withJob)
                            .orElse(refs);
                    out.add(new Pending(
                            closedAt.get(),
                            "edit:" + id + ":closed",
                            row(key, pr, actor, op, reason, Optional.empty(), Optional.empty(), closed)));
                });
        return out;
    }

    private static List<Pending> dispositions(JdbcClient jdbc, JsonNode finding, FindingKey key, int pr) {
        Optional<String> fileId = SnapshotJson.text(finding, "file_id");
        if (fileId.isEmpty()) {
            return List.of();
        }
        List<Pending> out = new ArrayList<>();
        jdbc.sql("SELECT job_id, disposition, rationale, by FROM disposition WHERE file_id = ? AND merged = 1"
                        + " ORDER BY job_id")
                .param(fileId.get())
                .query((rs, row) -> EventScopes.rowNode(rs))
                .list()
                .forEach(d -> {
                    String jobText = d.path("job_id").asString();
                    Optional<JobId> job = job(jobText);
                    if (job.isEmpty()) {
                        return;
                    }
                    boolean human = "human".equals(d.path("by").asString());
                    String why = d.path("disposition").asString() + ": "
                            + d.path("rationale").asString();
                    out.add(new Pending(
                            Ulid.timestamp(job.get().value()),
                            "disposition:" + fileId.get() + ":" + jobText,
                            row(
                                    key,
                                    pr,
                                    human ? Actor.exportJob(job.get()) : Actor.reviewJob(job.get()),
                                    human ? EventOperation.EXPORTED : EventOperation.MERGED,
                                    cut(REASON + ": " + why),
                                    Optional.empty(),
                                    Optional.empty(),
                                    EventRefs.job(job.get()))));
                });
        return out;
    }

    private static EventScopes.Row row(
            FindingKey key,
            int pr,
            Actor actor,
            EventOperation op,
            String reason,
            Optional<FindingSnapshot> before,
            Optional<FindingSnapshot> after,
            EventRefs refs) {
        return new EventScopes.Row(
                key, pr, actor, op, Optional.of(reason), Optional.empty(), before, after, refs, true, Optional.empty());
    }

    /** A clock at the time of the event being written. */
    private static final class At extends Clock {
        private Instant now = Instant.EPOCH;

        String next(Instant time, UlidGenerator generator) {
            now = time;
            return generator.next();
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static Actor user(Optional<String> name) {
        return name.filter(n -> !n.isBlank()).map(Actor::user).orElseGet(Actor::system);
    }

    private static Optional<JobId> job(@Nullable String text) {
        return text != null && Ulid.isValid(text) ? Optional.of(JobId.of(text)) : Optional.empty();
    }

    private static String cut(String text) {
        return text.length() <= REASON_MAX ? text : text.substring(0, REASON_MAX);
    }
}
