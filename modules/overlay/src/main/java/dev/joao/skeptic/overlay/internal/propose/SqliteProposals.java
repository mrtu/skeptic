package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.core.overlay.ProposalResult;
import dev.joao.skeptic.overlay.propose.Conflict;
import dev.joao.skeptic.overlay.propose.FindingOutStatus;
import dev.joao.skeptic.overlay.propose.ProposalChange;
import dev.joao.skeptic.overlay.propose.ProposalContext;
import dev.joao.skeptic.overlay.propose.ProposalLimits;
import dev.joao.skeptic.overlay.propose.ProposalStatus;
import dev.joao.skeptic.overlay.propose.Proposals;
import dev.joao.skeptic.overlay.propose.QueuedFinding;
import dev.joao.skeptic.overlay.propose.StoredProposal;
import dev.joao.skeptic.overlay.propose.Validation;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * {@link Proposals} in {@code overlay_proposal} and {@code overlay_finding_out} (DESIGN §12). Validation runs outside
 * any transaction, and a change is written only when the row is still at the version it validated, so a concurrent
 * change is refused rather than overwritten. Queued findings are counted and checked for duplicates within their job
 * under one lock, so two at once can't pass the cap together.
 */
public final class SqliteProposals implements Proposals {
    private static final String PROPOSAL_COLUMNS = "id, job, pr, base_sha, head_sha, kind, module, payload_json,"
            + " validation_json, status, replace, version, created_at, decided_at, applied_commit";
    private static final String FINDING_COLUMNS = "id, job, pr, base_sha, head_sha, module, payload_json,"
            + " validation_json, status, created_at, overlay_id";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ProposalValidator validator;
    private final ProposalLimits limits;
    private final Clock clock;
    private final UlidGenerator ids;
    private final Object findingLock = new Object();

    public SqliteProposals(
            DataSource dataSource, ProposalValidator validator, ProposalLimits limits, Clock clock, UlidGenerator ids) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.validator = validator;
        this.limits = limits;
        this.clock = clock;
        this.ids = ids;
    }

    @Override
    public ProposalResult propose(ReviewScope scope, OverlayProposal proposal) {
        return submit(ProposalContext.of(scope), proposal);
    }

    @Override
    public ProposalResult submit(ProposalContext context, OverlayProposal proposal) {
        if (!proposal.job().equals(context.job())) {
            return new ProposalResult.Rejected(List.of("the proposal's job is not its context's job"));
        }
        Validation validation =
                validator.validate(context, proposal.kind(), proposal.module(), proposal.payloadJson(), false);
        if (proposal.kind() == ProposalKind.FINDING) {
            return queueFinding(context, proposal, validation);
        }
        if (!validation.problems().isEmpty()) {
            return new ProposalResult.Rejected(validation.problems());
        }
        String id = ids.next();
        String now = clock.instant().toString();
        jdbc.update(
                "INSERT INTO overlay_proposal (id, job, pr, base_sha, head_sha, kind, module, payload_json,"
                        + " validation_json, status, replace, version, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'proposed', 0, 1, ?, ?)",
                id,
                context.job().map(JobId::value).orElse(null),
                context.pr().value(),
                context.base().hex(),
                context.head().hex(),
                proposal.kind().name(),
                proposal.module(),
                proposal.payloadJson(),
                ValidationJson.write(validation),
                now,
                now);
        return new ProposalResult.Queued(id);
    }

    private ProposalResult queueFinding(ProposalContext context, OverlayProposal proposal, Validation validation) {
        if (context.job().isEmpty()) {
            return new ProposalResult.Rejected(List.of("an overlay finding comes from a review job"));
        }
        List<String> reasons = new ArrayList<>(validation.problems());
        validation.conflicts().stream().map(Conflict::what).forEach(what -> reasons.add("duplicates " + what));
        if (!reasons.isEmpty()) {
            return new ProposalResult.Rejected(reasons);
        }
        JobId job = context.job().get();
        synchronized (findingLock) {
            List<QueuedFinding> existing = findings(job).stream()
                    .filter(f -> f.status() != FindingOutStatus.SKIPPED)
                    .toList();
            if (existing.size() >= limits.findingsPerJob()) {
                return new ProposalResult.Rejected(List.of("this job already reported " + existing.size()
                        + " overlay findings, the most one job may. Keep the most important ones"));
            }
            for (QueuedFinding other : existing) {
                if (sameFinding(validation, other.validation())) {
                    return new ProposalResult.Rejected(List.of("duplicates the overlay finding " + other.id()
                            + " this job already reported on the same code"));
                }
            }
            String id = ids.next();
            String now = clock.instant().toString();
            jdbc.update(
                    "INSERT INTO overlay_finding_out (id, job, pr, base_sha, head_sha, module, payload_json,"
                            + " validation_json, status, created_at, updated_at)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'queued', ?, ?)",
                    id,
                    job.value(),
                    context.pr().value(),
                    context.base().hex(),
                    context.head().hex(),
                    proposal.module(),
                    proposal.payloadJson(),
                    ValidationJson.write(validation),
                    now,
                    now);
            return new ProposalResult.Queued(id);
        }
    }

    /** Two findings of a job are one when they are on a common symbol, or cite the same evidence. */
    private static boolean sameFinding(Validation a, Validation b) {
        Optional<JsonNode> x = a.normalized().flatMap(Json::object);
        Optional<JsonNode> y = b.normalized().flatMap(Json::object);
        if (x.isEmpty() || y.isEmpty()) {
            return false;
        }
        Set<String> symbols = strings(x.get().path("symbols"));
        symbols.retainAll(strings(y.get().path("symbols")));
        return !symbols.isEmpty()
                || strings(x.get().path("evidence")).equals(strings(y.get().path("evidence")));
    }

    private static Set<String> strings(JsonNode array) {
        Set<String> out = new HashSet<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    @Override
    public List<StoredProposal> list(ProposalStatus status) {
        return jdbc.query(
                "SELECT " + PROPOSAL_COLUMNS + " FROM overlay_proposal WHERE status = ? ORDER BY created_at, id",
                SqliteProposals::proposal,
                status.key());
    }

    @Override
    public List<StoredProposal> forPr(PrNumber pr) {
        return jdbc.query(
                "SELECT " + PROPOSAL_COLUMNS + " FROM overlay_proposal WHERE pr = ? ORDER BY created_at, id",
                SqliteProposals::proposal,
                pr.value());
    }

    @Override
    public Optional<StoredProposal> get(String id) {
        return jdbc
                .query(
                        "SELECT " + PROPOSAL_COLUMNS + " FROM overlay_proposal WHERE id = ?",
                        SqliteProposals::proposal,
                        id)
                .stream()
                .findFirst();
    }

    /** A proposal and the version of its row, read together. */
    private record Versioned(StoredProposal proposal, long version) {}

    private Optional<Versioned> versioned(String id) {
        return jdbc
                .query(
                        "SELECT " + PROPOSAL_COLUMNS + " FROM overlay_proposal WHERE id = ?",
                        (rs, n) -> new Versioned(proposal(rs, n), rs.getLong("version")),
                        id)
                .stream()
                .findFirst();
    }

    @Override
    public ProposalChange edit(String id, String payloadJson) {
        return change(id, Set.of(ProposalStatus.PROPOSED, ProposalStatus.APPROVED), current -> {
            Validation v = validator.validate(current.context(), current.kind(), current.module(), payloadJson, false);
            return new Update(payloadJson, v, ProposalStatus.PROPOSED, false, Optional.empty(), Optional.empty());
        });
    }

    @Override
    public ProposalChange approve(String id) {
        return change(id, Set.of(ProposalStatus.PROPOSED), current -> {
            Validation v = revalidate(current, current.replace());
            if (!v.ok()) {
                return new Update(
                        current.payloadJson(),
                        v,
                        ProposalStatus.PROPOSED,
                        current.replace(),
                        Optional.empty(),
                        Optional.of("the validation is " + v.outcome().name().toLowerCase(java.util.Locale.ROOT)
                                + ": every check must run and pass, and every conflict be replaced, before approval"));
            }
            return new Update(
                    current.payloadJson(),
                    v,
                    ProposalStatus.APPROVED,
                    current.replace(),
                    Optional.of(clock.instant()),
                    Optional.empty());
        });
    }

    @Override
    public ProposalChange reject(String id) {
        return change(
                id,
                Set.of(ProposalStatus.PROPOSED, ProposalStatus.APPROVED),
                current -> new Update(
                        current.payloadJson(),
                        current.validation(),
                        ProposalStatus.REJECTED,
                        current.replace(),
                        Optional.of(clock.instant()),
                        Optional.empty()));
    }

    @Override
    public ProposalChange replace(String id) {
        return change(id, Set.of(ProposalStatus.PROPOSED), current -> {
            if (current.validation().conflicts().isEmpty()) {
                Validation v = revalidate(current, false);
                return new Update(
                        current.payloadJson(),
                        v,
                        ProposalStatus.PROPOSED,
                        current.replace(),
                        Optional.empty(),
                        Optional.of(
                                v.conflicts().isEmpty()
                                        ? "it conflicts with nothing, so there is nothing to" + " replace"
                                        : "its conflicts changed: look at them again, then replace"));
            }
            Validation v = revalidate(current, true);
            return new Update(
                    current.payloadJson(), v, ProposalStatus.PROPOSED, true, Optional.empty(), Optional.empty());
        });
    }

    @Override
    public ProposalChange markApplied(String id, Optional<CommitSha> commit) {
        Optional<StoredProposal> current = get(id);
        if (current.isEmpty()) {
            return new ProposalChange.NotFound(id);
        }
        int rows = jdbc.update(
                "UPDATE overlay_proposal SET status = 'applied', applied_commit = ?, updated_at = ?,"
                        + " version = version + 1 WHERE id = ? AND status = 'approved'",
                commit.map(CommitSha::hex).orElse(null),
                clock.instant().toString(),
                id);
        StoredProposal now = get(id).orElseThrow();
        return rows == 1
                ? new ProposalChange.Changed(now)
                : new ProposalChange.Refused(
                        now,
                        "only an approved proposal can be applied, this one is "
                                + now.status().key());
    }

    private Validation revalidate(StoredProposal current, boolean replace) {
        return validator.validate(current.context(), current.kind(), current.module(), current.payloadJson(), replace);
    }

    /** What a change writes, and why it was refused when it was. */
    private record Update(
            String payloadJson,
            Validation validation,
            ProposalStatus status,
            boolean replace,
            Optional<Instant> decidedAt,
            Optional<String> refusal) {}

    private interface Planner {
        Update plan(StoredProposal current);
    }

    /**
     * Validates outside any transaction, then writes only when the row is still at the version read: the user's
     * change wins over nothing it did not see.
     */
    private ProposalChange change(String id, Set<ProposalStatus> from, Planner planner) {
        Optional<Versioned> read = versioned(id);
        if (read.isEmpty()) {
            return new ProposalChange.NotFound(id);
        }
        StoredProposal current = read.get().proposal();
        long version = read.get().version();
        if (!from.contains(current.status())) {
            return new ProposalChange.Refused(
                    current,
                    "it is " + current.status().key() + ", and this needs it "
                            + from.stream().map(ProposalStatus::key).sorted().toList());
        }
        Update update = planner.plan(current);
        Boolean written = tx.execute(status -> jdbc.update(
                        "UPDATE overlay_proposal SET payload_json = ?, validation_json = ?, status = ?, replace = ?,"
                                + " decided_at = COALESCE(?, decided_at), updated_at = ?, version = version + 1"
                                + " WHERE id = ? AND version = ?",
                        update.payloadJson(),
                        ValidationJson.write(update.validation()),
                        update.status().key(),
                        update.replace() ? 1 : 0,
                        update.decidedAt().map(Instant::toString).orElse(null),
                        clock.instant().toString(),
                        id,
                        version)
                == 1);
        StoredProposal now = get(id).orElseThrow();
        if (!Boolean.TRUE.equals(written)) {
            return new ProposalChange.Refused(now, "it changed meanwhile: look at it again");
        }
        return update.refusal()
                .<ProposalChange>map(reason -> new ProposalChange.Refused(now, reason))
                .orElseGet(() -> new ProposalChange.Changed(now));
    }

    @Override
    public List<QueuedFinding> queuedFindings(JobId job) {
        List<QueuedFinding> out = new ArrayList<>();
        for (QueuedFinding f : findings(job)) {
            if (f.status() != FindingOutStatus.QUEUED) {
                continue;
            }
            Validation v = validator.validate(f.context(), ProposalKind.FINDING, f.module(), f.payloadJson(), false);
            jdbc.update(
                    "UPDATE overlay_finding_out SET validation_json = ?, updated_at = ? WHERE id = ? AND status ="
                            + " 'queued'",
                    ValidationJson.write(v),
                    clock.instant().toString(),
                    f.id());
            out.add(new QueuedFinding(
                    f.id(), f.context(), f.module(), f.payloadJson(), v, f.status(), f.createdAt(), f.overlayId()));
        }
        return out;
    }

    private List<QueuedFinding> findings(JobId job) {
        return jdbc.query(
                "SELECT " + FINDING_COLUMNS + " FROM overlay_finding_out WHERE job = ? ORDER BY created_at, id",
                SqliteProposals::finding,
                job.value());
    }

    @Override
    public boolean markImported(String findingId, Optional<String> overlayId) {
        return jdbc.update(
                        "UPDATE overlay_finding_out SET status = 'imported', overlay_id = ?, updated_at = ?"
                                + " WHERE id = ? AND status = 'queued'",
                        overlayId.orElse(null),
                        clock.instant().toString(),
                        findingId)
                == 1;
    }

    @Override
    public boolean markSkipped(String findingId) {
        return jdbc.update(
                        "UPDATE overlay_finding_out SET status = 'skipped', updated_at = ? WHERE id = ? AND status ="
                                + " 'queued'",
                        clock.instant().toString(),
                        findingId)
                == 1;
    }

    private static ProposalContext context(ResultSet rs) throws SQLException {
        return new ProposalContext(
                optional(rs.getString("job")).map(JobId::of),
                PrNumber.of(rs.getInt("pr")),
                CommitSha.of(rs.getString("base_sha")),
                CommitSha.of(rs.getString("head_sha")));
    }

    private static StoredProposal proposal(ResultSet rs, int row) throws SQLException {
        return new StoredProposal(
                rs.getString("id"),
                context(rs),
                ProposalKind.valueOf(rs.getString("kind")),
                rs.getString("module"),
                rs.getString("payload_json"),
                ValidationJson.read(rs.getString("validation_json")),
                ProposalStatus.ofKey(rs.getString("status")),
                rs.getInt("replace") == 1,
                Instant.parse(rs.getString("created_at")),
                optional(rs.getString("decided_at")).map(Instant::parse),
                optional(rs.getString("applied_commit")).map(CommitSha::of));
    }

    private static QueuedFinding finding(ResultSet rs, int row) throws SQLException {
        return new QueuedFinding(
                rs.getString("id"),
                context(rs),
                rs.getString("module"),
                rs.getString("payload_json"),
                ValidationJson.read(rs.getString("validation_json")),
                FindingOutStatus.ofKey(rs.getString("status")),
                Instant.parse(rs.getString("created_at")),
                optional(rs.getString("overlay_id")));
    }

    private static Optional<String> optional(@Nullable String value) {
        return Optional.ofNullable(value);
    }
}
