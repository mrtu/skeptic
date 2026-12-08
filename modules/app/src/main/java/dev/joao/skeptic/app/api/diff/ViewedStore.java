package dev.joao.skeptic.app.api.diff;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The files a user marked viewed, per PR and path, with the fingerprint of the file's content when it was marked.
 * A mark holds while the file at the viewed head has that fingerprint, so it survives a push that leaves the file
 * alone and lapses when the file changes, as on GitHub.
 *
 * <p>The table is the app's own and is created here: {@code app} has no migration directory yet (APP-3 asks the
 * coordinator to move it into a {@code ModuleSchema}).
 */
@Component
public class ViewedStore {

    private final JdbcClient jdbc;
    private final Clock clock;

    public ViewedStore(DataSource dataSource, Clock clock) {
        this.jdbc = JdbcClient.create(dataSource);
        this.clock = clock;
        jdbc.sql("""
                        CREATE TABLE IF NOT EXISTS app_viewed (
                            pr_number INTEGER NOT NULL,
                            path TEXT NOT NULL,
                            fingerprint TEXT NOT NULL,
                            viewed_at TEXT NOT NULL,
                            PRIMARY KEY (pr_number, path)
                        )""").update();
    }

    /** Marks {@code path} viewed with the fingerprint of its content at the viewed head. */
    public void mark(PrNumber pr, RepoPath path, String fingerprint) {
        jdbc.sql("""
                        INSERT INTO app_viewed (pr_number, path, fingerprint, viewed_at) VALUES (?, ?, ?, ?)
                        ON CONFLICT (pr_number, path) DO UPDATE
                        SET fingerprint = excluded.fingerprint, viewed_at = excluded.viewed_at""")
                .param(pr.value())
                .param(path.value())
                .param(fingerprint)
                .param(clock.instant().toString())
                .update();
    }

    public void unmark(PrNumber pr, RepoPath path) {
        jdbc.sql("DELETE FROM app_viewed WHERE pr_number = ? AND path = ?")
                .param(pr.value())
                .param(path.value())
                .update();
    }

    /** The fingerprint {@code path} was marked viewed with, if it is. */
    public Optional<String> fingerprint(PrNumber pr, RepoPath path) {
        return jdbc.sql("SELECT fingerprint FROM app_viewed WHERE pr_number = ? AND path = ?")
                .param(pr.value())
                .param(path.value())
                .query(String.class)
                .optional();
    }

    /** Every path of the PR marked viewed, with its fingerprint. */
    public Map<String, String> fingerprints(PrNumber pr) {
        Map<String, String> marks = new HashMap<>();
        jdbc.sql("SELECT path, fingerprint FROM app_viewed WHERE pr_number = ?")
                .param(pr.value())
                .query((rs, row) -> Map.entry(rs.getString("path"), rs.getString("fingerprint")))
                .list()
                .forEach(mark -> marks.put(mark.getKey(), mark.getValue()));
        return marks;
    }
}
