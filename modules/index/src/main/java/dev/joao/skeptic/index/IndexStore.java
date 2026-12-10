package dev.joao.skeptic.index;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The commit lifecycle in {@code index.db}. Each run has its own row: it starts {@code INDEXING}, then becomes
 * {@code READY} or {@code FAILED}.
 *
 * <ul>
 *   <li>A re-index of a {@code READY} commit runs beside it, and replaces it only when the new run is
 *       {@code READY}. A failed re-index keeps the earlier facts readable.
 *   <li>A commit's status is its {@code READY} run if it has one, or else its latest run.
 *   <li>Pruning keeps the commits the caller names (DESIGN §12: master's latest two, the overlay commit, and the
 *       heads and bases of open PRs), and never touches a run that is indexing.
 *   <li>Row ids are never reused, so a writer that outlives its row can never write into another commit.
 *       {@link #ready} and {@link #failed} on a row that is gone drop the run's rows and return.
 * </ul>
 *
 * <p>One run per commit at a time: the caller (the index job) serialises runs.
 */
public final class IndexStore {

    private static final List<String> COMMIT_TABLES =
            List.of("reference", "symbol", "override", "entry_point", "compile_error", "name", "file");

    /** The run whose status a commit shows: its ready run, or else its latest. */
    private static final String CURRENT_RUN =
            "SELECT id FROM commit_index WHERE sha = ? ORDER BY status = 'READY' DESC, id DESC LIMIT 1";

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public IndexStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
        this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    /**
     * Starts a run and records it as indexing. Drops the commit's earlier failed or unfinished runs, and keeps a
     * ready one until this run is ready. Returns the run's row id.
     */
    public long begin(CommitSha commit, Instant startedAt) {
        Long id = transactions.execute(status -> {
            jdbc.sql("SELECT id FROM commit_index WHERE sha = ? AND status <> 'READY'")
                    .param(commit.hex())
                    .query(Long.class)
                    .list()
                    .forEach(this::deleteRun);
            jdbc.sql("INSERT INTO commit_index (sha, status, started_at) VALUES (?, 'INDEXING', ?)")
                    .params(commit.hex(), startedAt.toString())
                    .update();
            return jdbc.sql("SELECT max(id) FROM commit_index WHERE sha = ? AND status = 'INDEXING'")
                    .param(commit.hex())
                    .query(Long.class)
                    .single();
        });
        if (id == null) {
            throw new IllegalStateException("No row id for " + commit);
        }
        return id;
    }

    /**
     * The figures a successful run records.
     *
     * @param skippedUnits source files whose extraction failed, so their facts are missing
     */
    public record Completion(
            int files,
            int generatedFiles,
            double resolutionRate,
            int callSites,
            Map<String, Integer> unresolvedTypes,
            List<String> missingArtifacts,
            int compileErrors,
            Optional<String> note,
            OptionalLong heapPeakBytes,
            int skippedUnits) {
        public Completion {
            unresolvedTypes = Map.copyOf(unresolvedTypes);
            missingArtifacts = List.copyOf(missingArtifacts);
        }

        /** A completion with no skipped units. */
        public Completion(
                int files,
                int generatedFiles,
                double resolutionRate,
                int callSites,
                Map<String, Integer> unresolvedTypes,
                List<String> missingArtifacts,
                int compileErrors,
                Optional<String> note,
                OptionalLong heapPeakBytes) {
            this(
                    files,
                    generatedFiles,
                    resolutionRate,
                    callSites,
                    unresolvedTypes,
                    missingArtifacts,
                    compileErrors,
                    note,
                    heapPeakBytes,
                    0);
        }
    }

    /**
     * Marks a run ready, replacing every other run of its commit. A run whose row is gone only loses its rows. A run
     * that is no longer {@code INDEXING} keeps its state: one the app failed meanwhile (a timeout, a cancel, its
     * parent gone) loses the rows written since, and the commit keeps its earlier ready run.
     */
    public void ready(long id, Completion completion, Instant finishedAt) {
        transactions.executeWithoutResult(status -> {
            Optional<Run> run = runRow(id);
            if (run.isEmpty()) {
                deleteRun(id);
                return;
            }
            if (run.get().state() == IndexStatus.State.FAILED) {
                deleteFacts(id);
                return;
            }
            if (run.get().state() != IndexStatus.State.INDEXING) {
                return;
            }
            jdbc.sql("SELECT id FROM commit_index WHERE sha = ? AND id <> ?")
                    .params(run.get().sha(), id)
                    .query(Long.class)
                    .list()
                    .forEach(this::deleteRun);
            jdbc.sql("""
                            UPDATE commit_index SET status = 'READY', files = ?, generated_files = ?,
                                resolution_rate = ?, call_sites = ?, unresolved_types = ?, missing_artifacts = ?,
                                compile_errors = ?, error = ?, finished_at = ?, duration_ms = ?, heap_peak_bytes = ?,
                                skipped_units = ?
                            WHERE id = ?""")
                    .param(1, completion.files())
                    .param(2, completion.generatedFiles())
                    .param(3, completion.resolutionRate())
                    .param(4, completion.callSites())
                    .param(5, JSON.writeValueAsString(completion.unresolvedTypes()))
                    .param(6, JSON.writeValueAsString(completion.missingArtifacts()))
                    .param(7, completion.compileErrors())
                    .param(8, completion.note().orElse(null))
                    .param(9, finishedAt.toString())
                    .param(
                            10,
                            Duration.between(run.get().startedAt(), finishedAt).toMillis())
                    .param(
                            11,
                            completion.heapPeakBytes().isPresent()
                                    ? completion.heapPeakBytes().getAsLong()
                                    : null)
                    .param(12, completion.skippedUnits())
                    .param(13, id)
                    .update();
        });
    }

    /**
     * Marks a run failed and drops its partial rows, keeping the reason. A ready run of the same commit stays. A
     * run whose row is gone only loses its rows.
     */
    public void failed(long id, String error, Instant finishedAt) {
        transactions.executeWithoutResult(status -> {
            for (String table : COMMIT_TABLES) {
                jdbc.sql("DELETE FROM " + table + " WHERE commit_id = ?")
                        .param(id)
                        .update();
            }
            runRow(id)
                    .ifPresent(run -> jdbc.sql("""
                                    UPDATE commit_index SET status = 'FAILED', error = ?, finished_at = ?,
                                        duration_ms = ?
                                    WHERE id = ?""")
                            .params(
                                    error,
                                    finishedAt.toString(),
                                    Duration.between(run.startedAt(), finishedAt)
                                            .toMillis(),
                                    id)
                            .update());
        });
    }

    /** The error of a run a stopped process left indexing (an app stopped or killed mid-run). */
    public static final String INTERRUPTED = "interrupted";

    /** The error of a run whose job was cancelled. */
    public static final String CANCELLED = "cancelled";

    /** The error of a run that found {@code index.db} busy, whatever the exception said (wave UXa review, F22-2). */
    public static final String BUSY = "index.db busy";

    /** Marks runs left indexing by a stopped process as failed. Call at start-up. Returns how many. */
    public int failInterrupted(Instant now) {
        return failIndexing(INTERRUPTED, now);
    }

    /**
     * Marks every run still indexing failed with {@code error}: {@link #CANCELLED} for a cancel, or why the process
     * died. Only one index runs at a time, so the run left indexing is the caller's. Returns how many.
     */
    public int failIndexing(String error, Instant now) {
        List<Long> ids = jdbc.sql("SELECT id FROM commit_index WHERE status = 'INDEXING'")
                .query(Long.class)
                .list();
        ids.forEach(id -> failed(id, error, now));
        return ids.size();
    }

    /**
     * Whether a failed run was only stopped and says nothing of its commit (wave M3b review, NX-3, NX-4): cancelled,
     * interrupted by a stopped app, or failed on {@code index.db} being busy (a prune beside the child). A scheduler
     * indexes such a commit again. Any other failure (a timeout, a child out of memory) would fail again.
     */
    public static boolean onlyStopped(IndexReport report) {
        if (report.state() != IndexStatus.State.FAILED) {
            return false;
        }
        String error = report.error().orElse("");
        return error.equals(INTERRUPTED)
                || error.equals(CANCELLED)
                || error.equals(BUSY)
                || error.contains("SQLITE_BUSY")
                || error.contains("database is locked");
    }

    /** The commit's status run: its ready run, or else its latest. */
    public Optional<IndexReport> report(CommitSha commit) {
        return currentRun(commit).flatMap(this::run);
    }

    /** One run's report, by the row id {@link #begin} returned. */
    public Optional<IndexReport> run(long id) {
        return jdbc.sql("SELECT * FROM commit_index WHERE id = ?")
                .param(id)
                .query((rs, n) -> report(rs))
                .optional();
    }

    /** Every recorded commit, any state, in the order first recorded. */
    public List<CommitSha> commits() {
        return jdbc.sql("SELECT sha FROM commit_index GROUP BY sha ORDER BY min(id)")
                .query((rs, n) -> CommitSha.of(rs.getString(1)))
                .list();
    }

    /**
     * Deletes the runs of every commit not in {@code keep}, with their rows, except runs that are indexing. Returns
     * the commits that lost a run.
     */
    public List<CommitSha> prune(Set<CommitSha> keep) {
        Set<CommitSha> kept = new HashSet<>(keep);
        List<CommitSha> doomed = jdbc
                .sql("SELECT sha FROM commit_index WHERE status <> 'INDEXING' GROUP BY sha ORDER BY min(id)")
                .query((rs, n) -> CommitSha.of(rs.getString(1)))
                .list()
                .stream()
                .filter(c -> !kept.contains(c))
                .toList();
        doomed.forEach(c -> transactions.executeWithoutResult(
                status -> jdbc.sql("SELECT id FROM commit_index WHERE sha = ? AND status <> 'INDEXING'")
                        .param(c.hex())
                        .query(Long.class)
                        .list()
                        .forEach(this::deleteRun)));
        return doomed;
    }

    /** The first {@code limit} compile errors of a commit's status run, by path and line. */
    public List<CompileError> compileErrors(CommitSha commit, int limit) {
        return compileErrors(commit, Optional.empty(), limit);
    }

    /**
     * The first {@code limit} compile errors of a commit's status run in one file, or in every file when the path
     * is empty, by path and line. The path is matched in the query, so a file late in the order is answered however
     * many errors other files have.
     */
    public List<CompileError> compileErrors(CommitSha commit, Optional<RepoPath> path, int limit) {
        String only = path.map(RepoPath::value).orElse("");
        return currentRun(commit)
                .map(id -> jdbc.sql("""
                                SELECT f.path, e.line, e.message FROM compile_error e
                                JOIN file f ON f.commit_id = e.commit_id AND f.id = e.file_id
                                WHERE e.commit_id = ? AND (? = '' OR f.path = ?)
                                ORDER BY f.path, e.line LIMIT ?""")
                        .params(id, only, only, limit)
                        .query((rs, n) -> new CompileError(RepoPath.of(rs.getString(1)), rs.getInt(2), rs.getString(3)))
                        .list())
                .orElse(List.of());
    }

    private Optional<Long> currentRun(CommitSha commit) {
        return jdbc.sql(CURRENT_RUN).param(commit.hex()).query(Long.class).optional();
    }

    private record Run(String sha, Instant startedAt, IndexStatus.State state) {}

    private Optional<Run> runRow(long id) {
        return jdbc.sql("SELECT sha, started_at, status FROM commit_index WHERE id = ?")
                .param(id)
                .query((rs, n) -> new Run(
                        rs.getString(1), Instant.parse(rs.getString(2)), IndexStatus.State.valueOf(rs.getString(3))))
                .optional();
    }

    private void deleteRun(long id) {
        deleteFacts(id);
        jdbc.sql("DELETE FROM commit_index WHERE id = ?").param(id).update();
    }

    /** The run's rows in every fact table, keeping its {@code commit_index} row. */
    private void deleteFacts(long id) {
        for (String table : COMMIT_TABLES) {
            jdbc.sql("DELETE FROM " + table + " WHERE commit_id = ?").param(id).update();
        }
    }

    private IndexReport report(ResultSet rs) throws SQLException {
        String finished = rs.getString("finished_at");
        long duration = rs.getLong("duration_ms");
        boolean hasDuration = !rs.wasNull();
        long heap = rs.getLong("heap_peak_bytes");
        boolean hasHeap = !rs.wasNull();
        return new IndexReport(
                CommitSha.of(rs.getString("sha")),
                IndexStatus.State.valueOf(rs.getString("status")),
                rs.getInt("files"),
                rs.getInt("generated_files"),
                rs.getDouble("resolution_rate"),
                rs.getInt("call_sites"),
                JSON.readValue(rs.getString("unresolved_types"), new TypeReference<Map<String, Integer>>() {}),
                JSON.readValue(rs.getString("missing_artifacts"), new TypeReference<List<String>>() {}),
                rs.getInt("compile_errors"),
                Optional.ofNullable(rs.getString("error")),
                Instant.parse(rs.getString("started_at")),
                Optional.ofNullable(finished).map(Instant::parse),
                hasDuration ? Optional.of(Duration.ofMillis(duration)) : Optional.empty(),
                hasHeap ? OptionalLong.of(heap) : OptionalLong.empty(),
                rs.getInt("skipped_units"),
                rs.getLong("id"));
    }
}
