package dev.joao.skeptic.workflows.rebase;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.review.RebaseRecord;
import dev.joao.skeptic.core.review.RebaseResult;
import dev.joao.skeptic.core.review.RebaseVerdicts;
import java.time.Instant;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * {@link RebaseVerdicts} in {@code rebase_verdict} of the workflows schema ({@code V011}). Recording a (PR, from, to)
 * again replaces its row, so a resumed sync leaves one verdict. Among the verdicts for one head the newest recording
 * wins, and of two recorded at the same instant the later write.
 */
public final class SqliteRebaseVerdicts implements RebaseVerdicts {
    private final JdbcClient jdbc;

    public SqliteRebaseVerdicts(DataSource workflowsDb) {
        this.jdbc = JdbcClient.create(workflowsDb);
    }

    @Override
    public void record(RebaseRecord record) {
        // REPLACE deletes the old row and inserts a new one, so the replacement is also the latest write
        jdbc.sql("""
                        INSERT OR REPLACE INTO rebase_verdict
                            (pr, from_sha, to_sha, result, recorded_at, recorded_at_nanos, from_base)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """)
                .param(record.pr().value())
                .param(record.from().hex())
                .param(record.to().hex())
                .param(record.result().name())
                .param(record.recordedAt().toString())
                .param(nanos(record.recordedAt()))
                .param(record.fromBase().map(CommitSha::hex).orElse(null))
                .update();
    }

    @Override
    public Optional<RebaseRecord> forHead(PrNumber pr, CommitSha head) {
        return jdbc.sql("""
                        SELECT from_sha, to_sha, result, recorded_at, from_base FROM rebase_verdict
                        WHERE pr = ? AND to_sha = ?
                        ORDER BY recorded_at_nanos DESC, id DESC
                        LIMIT 1
                        """)
                .param(pr.value())
                .param(head.hex())
                .query((rs, row) -> read(pr, rs))
                .optional();
    }

    @Override
    public Optional<RebaseRecord> forPair(PrNumber pr, CommitSha from, CommitSha to) {
        return jdbc.sql("""
                        SELECT from_sha, to_sha, result, recorded_at, from_base FROM rebase_verdict
                        WHERE pr = ? AND from_sha = ? AND to_sha = ?
                        ORDER BY recorded_at_nanos DESC, id DESC
                        LIMIT 1
                        """)
                .param(pr.value())
                .param(from.hex())
                .param(to.hex())
                .query((rs, row) -> read(pr, rs))
                .optional();
    }

    private static RebaseRecord read(PrNumber pr, java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RebaseRecord(
                pr,
                CommitSha.of(rs.getString("from_sha")),
                CommitSha.of(rs.getString("to_sha")),
                RebaseResult.valueOf(rs.getString("result")),
                Instant.parse(rs.getString("recorded_at")),
                Optional.ofNullable(rs.getString("from_base")).map(CommitSha::of));
    }

    private static long nanos(Instant at) {
        return Math.addExact(Math.multiplyExact(at.getEpochSecond(), 1_000_000_000L), at.getNano());
    }
}
