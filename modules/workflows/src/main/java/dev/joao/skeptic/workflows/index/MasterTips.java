package dev.joao.skeptic.workflows.index;

import dev.joao.skeptic.core.model.CommitSha;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The tips of master the nightly enqueued, newest last (wave M3 review, WF4-3). The pruner keeps the newest and the
 * latest two whose index is ready (N19-4), so the facts of the previous nightly stay while the new one indexes. A PR's merge-base is on master too, which is why
 * master's index can't be told from git alone.
 */
public interface MasterTips {
    /** How many tips are kept recorded, newest first: enough to find the last two ready after a run of failures. */
    int RECORDED = 10;

    /** Records {@code tip} as the nightly's, unless it is the latest recorded already. */
    void record(CommitSha tip);

    /** The latest {@code n} tips recorded, newest first. */
    List<CommitSha> latest(int n);

    /**
     * The tips in {@code index_master_tip} of the workflows schema ({@code V010}), so they outlive a restart. The app
     * passes its main database.
     */
    static MasterTips sqlite(DataSource workflowsDb) {
        JdbcClient jdbc = JdbcClient.create(workflowsDb);
        return new MasterTips() {
            @Override
            public synchronized void record(CommitSha tip) {
                if (latest(1).contains(tip)) {
                    return;
                }
                jdbc.sql("INSERT INTO index_master_tip (sha) VALUES (?)")
                        .param(tip.hex())
                        .update();
                // Only the newest few matter
                jdbc.sql("DELETE FROM index_master_tip WHERE id NOT IN"
                                + " (SELECT id FROM index_master_tip ORDER BY id DESC LIMIT " + RECORDED + ")")
                        .update();
            }

            @Override
            public List<CommitSha> latest(int n) {
                return jdbc.sql("SELECT sha FROM index_master_tip ORDER BY id DESC LIMIT ?")
                        .param(n)
                        .query((rs, row) -> CommitSha.of(rs.getString(1)))
                        .list();
            }
        };
    }

    /** Tips kept in memory, for tests and for a wiring that has no database for them: lost at a restart. */
    static MasterTips inMemory() {
        List<CommitSha> tips = new ArrayList<>();
        return new MasterTips() {
            @Override
            public synchronized void record(CommitSha tip) {
                if (tips.isEmpty() || !tips.getLast().equals(tip)) {
                    tips.add(tip);
                }
            }

            @Override
            public synchronized List<CommitSha> latest(int n) {
                return tips.reversed().stream().limit(n).toList();
            }
        };
    }
}
