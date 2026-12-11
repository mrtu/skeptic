package dev.joao.skeptic.workflows.internal.analyse;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The analyse job's completed stages, one row per (PR, head, stage) in {@code analyse_stage} (V020, DESIGN §6: each
 * stage writes its result keyed by (PR, head, stage) and is idempotent).
 */
public final class AnalyseStages {
    /** The stages, in the order they run. */
    public static final List<String> STAGES = List.of("changes", "impact", "signals", "plan", "facts");

    /**
     * A completed stage.
     *
     * @param indexState both index sides when it ran, {@code <base>/<head>}
     * @param payload its result as JSON
     */
    public record Completed(String indexState, String payload) {}

    private final JdbcClient jdbc;

    public AnalyseStages(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    public Optional<Completed> find(PrNumber pr, CommitSha head, String stage) {
        return jdbc.sql("""
                        SELECT index_state, payload_json FROM analyse_stage
                        WHERE pr = ? AND head_sha = ? AND stage = ?
                        """)
                .param(pr.value())
                .param(head.hex())
                .param(stage)
                .query((rs, row) -> new Completed(rs.getString(1), rs.getString(2)))
                .optional();
    }

    /** Records a stage, replacing an earlier record of it. */
    public void complete(
            PrNumber pr, CommitSha head, String stage, String indexState, String payload, JobId job, Instant at) {
        jdbc.sql("""
                        INSERT OR REPLACE INTO analyse_stage
                            (pr, head_sha, stage, index_state, payload_json, job_id, completed_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)
                        """)
                .param(pr.value())
                .param(head.hex())
                .param(stage)
                .param(indexState)
                .param(payload)
                .param(job.value())
                .param(at.toString())
                .update();
    }

    /** Forgets every stage of a head, so the next analyse runs them all again. */
    public int reset(PrNumber pr, CommitSha head) {
        return jdbc.sql("DELETE FROM analyse_stage WHERE pr = ? AND head_sha = ?")
                .param(pr.value())
                .param(head.hex())
                .update();
    }
}
