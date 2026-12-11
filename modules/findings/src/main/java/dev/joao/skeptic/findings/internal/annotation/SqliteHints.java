package dev.joao.skeptic.findings.internal.annotation;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.annotation.HintAnnotations.HintAnchor;
import dev.joao.skeptic.findings.annotation.HintAnnotations.HintSource;
import dev.joao.skeptic.findings.annotation.HintAnnotations.StoredHint;
import dev.joao.skeptic.findings.internal.AnchorRows;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The {@code hint} rows of a PR's newest {@code REVIEW} job that left active hints, read-only. No port serves hints
 * by PR yet, so this reads the findings module's {@code hint} table joined to the jobs module's {@code job}, as the
 * explanation's hints do (AI-9). A hint's anchor is stored as the submission record's text form, which this reads
 * back: {@code AnchorInput[side=HEAD, path=a/B.java, lines=12-14, quotedText=..., role=PRIMARY]}.
 */
public final class SqliteHints implements HintSource {

    /** The most hints read for one PR, the cap {@code submit_hint} keeps per job. */
    static final int LIMIT = 100;

    private static final Pattern ANCHOR = Pattern.compile(
            "AnchorInput\\[side=(HEAD|BASE), path=(.+?), lines=(\\d{1,9})(?:-(\\d{1,9}))?, quotedText=(.*), "
                    + "role=(?:PRIMARY|RELATED)\\]",
            Pattern.DOTALL);

    private final JdbcClient jdbc;

    public SqliteHints(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public List<StoredHint> hints(PrNumber pr) {
        return jdbc
                .sql("""
                        SELECT h.id, h.job_id, j.head_sha, h.kind, h.text, h.state, h.anchor_json
                        FROM hint h JOIN job j ON j.id = h.job_id
                        WHERE h.state = 'ACTIVE' AND j.head_sha IS NOT NULL AND j.id = (
                            SELECT j2.id FROM job j2 JOIN hint h2 ON h2.job_id = j2.id
                            WHERE j2.type = 'REVIEW' AND j2.pr_number = ? AND h2.state = 'ACTIVE'
                            ORDER BY j2.id DESC LIMIT 1)
                        ORDER BY h.id
                        LIMIT ?
                        """)
                .param(pr.value())
                .param(LIMIT)
                .query((rs, row) -> {
                    Optional<CommitSha> head = sha(Optional.ofNullable(rs.getString("head_sha")));
                    Optional<HintAnchor> anchor =
                            Optional.ofNullable(rs.getString("anchor_json")).flatMap(SqliteHints::anchor);
                    String id = rs.getString("id");
                    String job = rs.getString("job_id");
                    String kind = rs.getString("kind");
                    String text = rs.getString("text");
                    String state = rs.getString("state");
                    return head.map(h -> new StoredHint(id, JobId.of(job), h, kind, text, state, anchor));
                })
                .list()
                .stream()
                .flatMap(Optional::stream)
                .toList();
    }

    @Override
    public String version(PrNumber pr) {
        return jdbc.sql("""
                        SELECT COALESCE(MAX(h.id), '') || ':' || COUNT(*) || ':'
                            || SUM(CASE WHEN h.state = 'ACTIVE' THEN 1 ELSE 0 END)
                        FROM hint h JOIN job j ON j.id = h.job_id
                        WHERE j.type = 'REVIEW' AND j.pr_number = ?
                        """).param(pr.value()).query(String.class).optional().orElse("");
    }

    /** A stored anchor read back from its text form, empty when it is not one or holds what the model refuses. */
    public static Optional<HintAnchor> anchor(String stored) {
        Matcher m = ANCHOR.matcher(stored);
        if (!m.matches()) {
            return Optional.empty();
        }
        try {
            int start = Integer.parseInt(m.group(3));
            int end = m.group(4) == null ? start : Integer.parseInt(m.group(4));
            return Optional.of(new HintAnchor(
                    Side.valueOf(m.group(1)),
                    RepoPath.of(m.group(2)),
                    LineRange.of(start, end),
                    AnchorRows.sha256(m.group(5))));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static Optional<CommitSha> sha(Optional<String> hex) {
        try {
            return hex.map(CommitSha::of);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
