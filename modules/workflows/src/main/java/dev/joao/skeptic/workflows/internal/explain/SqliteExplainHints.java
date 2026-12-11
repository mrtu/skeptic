package dev.joao.skeptic.workflows.internal.explain;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.workflows.explain.ExplainHints;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The review's hints in {@code skeptic.db}, read-only: the findings module's {@code hint} rows of the PR's
 * {@code REVIEW} jobs at the head. No port of the findings module serves hints by PR yet, so this reads the two
 * modules' tables, as the review history reads the jobs' (requested in the AI-9 report).
 */
public final class SqliteExplainHints implements ExplainHints {
    /** The most hints read for one explanation. */
    static final int LIMIT = 500;

    private final JdbcClient jdbc;

    public SqliteExplainHints(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public List<Hint> of(PrNumber pr, CommitSha head) {
        return jdbc.sql("""
                        SELECT h.kind, h.unit, h.text FROM hint h JOIN job j ON j.id = h.job_id
                        WHERE j.type = 'REVIEW' AND j.pr_number = ? AND j.head_sha = ? AND h.state = 'ACTIVE'
                        ORDER BY h.id
                        LIMIT ?
                        """)
                .param(pr.value())
                .param(head.hex())
                .param(LIMIT)
                .query((rs, row) ->
                        new Hint(rs.getString("kind"), Optional.ofNullable(rs.getString("unit")), rs.getString("text")))
                .list();
    }
}
