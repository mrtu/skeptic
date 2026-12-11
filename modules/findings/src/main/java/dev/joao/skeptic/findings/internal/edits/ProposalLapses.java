package dev.joao.skeptic.findings.internal.edits;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.EventRefs;
import dev.joao.skeptic.findings.internal.events.EventScope;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.EventSpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Proposals a merge or an export makes moot (finding-threads §3.2): one whose finding was closed lapses, as an edit of a
 * closed finding does at an export (W-2), except a reopen, which is what a closed finding takes. A reopen of a finding
 * that is open again lapses. A lapse is {@code REPLACED} with the reason in {@code closed_reason}, one
 * {@code PROPOSAL_LAPSED} event per finding, in a scope of its own inside the caller's.
 */
public final class ProposalLapses {
    private static final Set<FindingStatus> CLOSED =
            Set.of(FindingStatus.FIXED, FindingStatus.NOT_RELEVANT, FindingStatus.VOIDED);

    private ProposalLapses() {}

    /** Whether a status is a closed one: fixed, not relevant or voided. */
    public static boolean closed(FindingStatus status) {
        return CLOSED.contains(status);
    }

    /** Every finding of the PR with its status now. */
    public static Map<FindingKey, FindingStatus> statuses(JdbcClient jdbc, PrNumber pr) {
        Map<FindingKey, FindingStatus> out = new LinkedHashMap<>();
        jdbc.sql("SELECT key, status FROM finding WHERE pr_number = ?")
                .param(pr.value())
                .query((rs, row) ->
                        Map.entry(FindingKey.of(rs.getString("key")), FindingStatus.valueOf(rs.getString("status"))))
                .list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    /**
     * Lapses the proposals of the findings whose status the merge moved between open and closed. Runs in the merge's
     * transaction.
     */
    public static void afterMerge(
            JdbcClient jdbc,
            EventScopes events,
            PrNumber pr,
            Map<FindingKey, FindingStatus> before,
            Actor actor,
            JobId job,
            UlidGenerator ids) {
        Map<FindingKey, FindingStatus> after = statuses(jdbc, pr);
        Map<EditId, Map.Entry<FindingKey, String>> lapse = new LinkedHashMap<>();
        after.forEach((key, now) -> {
            FindingStatus was = before.get(key);
            if (was == null || closed(was) == closed(now)) {
                return;
            }
            boolean closedNow = closed(now);
            for (Row r : proposed(jdbc, key)) {
                boolean reopen = r.kind().equals("REOPEN");
                if (closedNow && !reopen) {
                    lapse.put(
                            r.id(),
                            Map.entry(
                                    key,
                                    "the review closed the finding (" + label(now) + "), so this proposal lapsed"));
                } else if (!closedNow && reopen) {
                    lapse.put(r.id(), Map.entry(key, "the review opened the finding again, so this reopen lapsed"));
                }
            }
        });
        if (lapse.isEmpty()) {
            return;
        }
        String now = Ulid.timestamp(ids.next()).toString();
        EventSpec spec = EventSpec.of(actor, EventOperation.PROPOSAL_LAPSED).refs(EventRefs.job(job));
        events.within(spec, scope -> {
            lapse.forEach((edit, why) -> lapse(jdbc, scope, why.getKey(), edit, why.getValue(), job.value(), now));
            return lapse.size();
        });
    }

    /**
     * Lapses every proposal of {@code job} still {@code PROPOSED}, with {@code reason}, in one scope by Skeptic that
     * names the job (T4-2, T4-5). Runs in the caller's transaction.
     *
     * @return how many lapsed
     */
    public static int ofJob(JdbcClient jdbc, EventScopes events, JobId job, String reason, UlidGenerator ids) {
        List<Map.Entry<FindingKey, EditId>> waiting = jdbc.sql("""
                        SELECT id, finding_key FROM pending_edit
                        WHERE proposed_by_job = ? AND origin = 'AGENT_PROPOSAL' AND state = 'PROPOSED' ORDER BY id
                        """)
                .param(job.value())
                .query((rs, row) ->
                        Map.entry(FindingKey.of(rs.getString("finding_key")), EditId.of(rs.getString("id"))))
                .list();
        if (waiting.isEmpty()) {
            return 0;
        }
        String now = Ulid.timestamp(ids.next()).toString();
        EventSpec spec = EventSpec.of(Actor.system(), EventOperation.PROPOSAL_LAPSED)
                .reason(reason)
                .refs(EventRefs.job(job));
        return events.within(spec, scope -> {
            waiting.forEach(w -> lapse(jdbc, scope, w.getKey(), w.getValue(), reason, job.value(), now));
            return waiting.size();
        });
    }

    /**
     * Closes one proposal as lapsed, if it is still proposed, and says so in the scope's event of its finding. Runs in
     * the caller's transaction and scope.
     */
    public static void lapse(
            JdbcClient jdbc,
            EventScope scope,
            FindingKey finding,
            EditId edit,
            String reason,
            String closedBy,
            String closedAt) {
        int closed = jdbc.sql("""
                        UPDATE pending_edit SET state = 'REPLACED', closed_by = ?, closed_at = ?, closed_reason = ?
                        WHERE id = ? AND state = 'PROPOSED'
                        """)
                .param(closedBy)
                .param(closedAt)
                .param(reason)
                .param(edit.value())
                .update();
        if (closed == 1) {
            scope.note(finding, Optional.of(EventOperation.PROPOSAL_LAPSED), Optional.of(reason), EventRefs.edit(edit));
        }
    }

    /** A proposal of the finding, still proposed. */
    public record Row(EditId id, String kind) {}

    /** The finding's proposals still {@code PROPOSED}, oldest first. */
    public static List<Row> proposed(JdbcClient jdbc, FindingKey finding) {
        return jdbc.sql("SELECT id, kind FROM pending_edit WHERE finding_key = ? AND state = 'PROPOSED' ORDER BY id")
                .param(finding.value())
                .query((rs, row) -> new Row(EditId.of(rs.getString("id")), rs.getString("kind")))
                .list();
    }

    private static String label(FindingStatus status) {
        return status.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}
