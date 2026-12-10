package dev.joao.skeptic.index;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CompileErrorSource;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.IndexBusyException;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import javax.sql.DataSource;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link CodeFacts} over {@code index.db}. Only commits whose index is {@code READY} have facts: a commit that is
 * indexing or failed reports its {@link #status} and otherwise answers like one that was never indexed.
 *
 * <p>The bulk streams read in pages, each a short query, so the single SQLite connection is never held between
 * elements and a caller may run other queries while it iterates. Pages walk the rowid ({@code NOT INDEXED}), since
 * SQLite would otherwise pick a commit index and sort every page.
 *
 * <p>A {@link #snapshot} holds one connection in a deferred read transaction for the whole query, so in WAL mode
 * every statement sees the state of its first read: a re-index swapped in or a prune committed later is not
 * seen until it ends. It never takes the write lock, so the indexer writes on beside it. Give it a pool of several
 * read connections ({@code SqliteDataSources.openReaders}), so other reads take another connection while a snapshot
 * holds one. A read that finds every connection busy past the pool's timeout throws {@link IndexBusyException}.
 */
public final class SqliteCodeFacts implements CodeFacts {

    static final int PAGE = 2_000;

    private static final String SYMBOL_COLUMNS = """
            s.rowid AS row_id, n.value AS id, s.kind, s.simple_name, s.signature, s.javadoc, f.path, s.start_line,
            s.end_line, s.name_line, s.name_col, s.name_end_col, e.value AS enclosing, s.modifiers, s.annotations
            FROM symbol s
            JOIN name n ON n.commit_id = s.commit_id AND n.id = s.name_id
            JOIN file f ON f.commit_id = s.commit_id AND f.id = s.file_id
            LEFT JOIN name e ON e.commit_id = s.commit_id AND e.id = s.enclosing_id
            """;

    private static final String REFERENCE_COLUMNS = """
            r.rowid AS row_id, fr.value AS from_id, t.value AS target, r.kind, f.path, r.line, r.col, r.end_line,
            r.end_col, r.confidence
            FROM reference r
            JOIN name fr ON fr.commit_id = r.commit_id AND fr.id = r.from_id
            JOIN name t ON t.commit_id = r.commit_id AND t.id = r.target_id
            JOIN file f ON f.commit_id = r.commit_id AND f.id = r.file_id
            """;

    private static final RowMapper<SymbolFact> SYMBOL = SqliteCodeFacts::symbol;
    private static final RowMapper<ReferenceFact> REFERENCE = SqliteCodeFacts::reference;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final DataSource dataSource;
    private final JdbcClient jdbc;
    private final IndexStore store;

    /** True for the facts a snapshot hands its query, which read through the snapshot's connection. */
    private final boolean inSnapshot;

    /**
     * Facts read through {@code dataSource}, typically a pool of read connections. A read that can't get a connection
     * in the pool's timeout throws {@link IndexBusyException}, never a wait without end or an empty answer.
     */
    public SqliteCodeFacts(DataSource dataSource) {
        this(new BusyAware(dataSource), false);
    }

    private SqliteCodeFacts(DataSource dataSource, boolean inSnapshot) {
        this.dataSource = dataSource;
        this.jdbc = JdbcClient.create(dataSource);
        this.store = new IndexStore(dataSource);
        this.inSnapshot = inSnapshot;
    }

    /**
     * Turns a pool's acquire timeout into {@link IndexBusyException}, which Spring's JDBC helpers pass on as it is, so
     * the API can answer 503 and a tool {@code index_busy} instead of an internal error.
     */
    private static final class BusyAware extends DelegatingDataSource {
        BusyAware(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            try {
                return obtainTargetDataSource().getConnection();
            } catch (SQLTransientConnectionException e) {
                throw busy(e);
            }
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            try {
                return obtainTargetDataSource().getConnection(username, password);
            } catch (SQLTransientConnectionException e) {
                throw busy(e);
            }
        }

        private static IndexBusyException busy(SQLTransientConnectionException e) {
            return new IndexBusyException(
                    "Every read connection to index.db stayed busy with other queries: " + e.getMessage(), e);
        }
    }

    /**
     * Runs {@code query} in one read transaction on one connection. The transaction is {@code DEFERRED}, begun by
     * hand: the connection's own transactions are {@code IMMEDIATE} and would take the write lock. It is always
     * rolled back, since it writes nothing. A snapshot inside a snapshot joins it.
     */
    @Override
    public <T> T snapshot(Function<CodeFacts, T> query) {
        if (inSnapshot) {
            return query.apply(this);
        }
        try (Connection connection = dataSource.getConnection()) {
            execute(connection, "BEGIN DEFERRED");
            try {
                return query.apply(new SqliteCodeFacts(new SingleConnectionDataSource(connection, true), true));
            } finally {
                execute(connection, "ROLLBACK");
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not read a snapshot of index.db: " + e.getMessage(), e);
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    /**
     * The store's compile errors through these facts' connection: a snapshot's own, or the pool's, where a wait past
     * its timeout is {@link IndexBusyException} (N20-1).
     */
    @Override
    public Optional<CompileErrorSource> compileErrors() {
        return Optional.of((commit, path, limit) -> store.compileErrors(commit, path, limit).stream()
                .map(e -> new CompileErrorSource.CompileError(e.path(), e.line(), e.message()))
                .toList());
    }

    @Override
    public Optional<IndexStatus> status(CommitSha commit) {
        return store.report(commit).map(IndexReport::status);
    }

    @Override
    public Optional<SymbolFact> symbol(CommitSha commit, SymbolId id) {
        return ready(commit)
                .flatMap(c -> nameId(c, id)
                        .flatMap(n -> jdbc.sql("SELECT " + SYMBOL_COLUMNS + " WHERE s.commit_id = ? AND s.name_id = ?")
                                .params(c, n)
                                .query(SYMBOL)
                                .optional()));
    }

    @Override
    public Optional<SymbolId> symbolAt(CommitSha commit, RepoPath path, int line, int column) {
        return ready(commit)
                .flatMap(c -> fileId(c, path)
                        .flatMap(f -> jdbc.sql("""
                        SELECT n.value FROM symbol s JOIN name n ON n.commit_id = s.commit_id AND n.id = s.name_id
                        WHERE s.commit_id = ? AND s.file_id = ?
                          AND (s.start_line < ? OR (s.start_line = ? AND s.start_col <= ?))
                          AND (s.end_line > ? OR (s.end_line = ? AND s.end_col > ?))
                        ORDER BY s.start_line DESC, s.start_col DESC, s.end_line, s.end_col
                        LIMIT 1""")
                                .params(c, f, line, line, column, line, line, column)
                                .query((rs, n) -> SymbolId.of(rs.getString(1)))
                                .optional()));
    }

    @Override
    public Optional<ReferenceFact> referenceAt(CommitSha commit, RepoPath path, int line, int column) {
        return ready(commit)
                .flatMap(c -> fileId(c, path)
                        .flatMap(f -> jdbc.sql("SELECT " + REFERENCE_COLUMNS + """
                         WHERE r.commit_id = ? AND r.file_id = ? AND r.line <= ? AND r.end_line >= ?
                          AND (r.line < ? OR r.col <= ?)
                          AND (r.end_line > ? OR r.end_col > ?)
                        ORDER BY r.line DESC, r.col DESC, r.end_line, r.end_col
                        LIMIT 1""")
                                .params(c, f, line, line, line, column, line, column)
                                .query(REFERENCE)
                                .optional()));
    }

    @Override
    public List<ReferenceFact> referencesIn(CommitSha commit, RepoPath path) {
        return ready(commit)
                .flatMap(c -> fileId(c, path)
                        .map(f -> jdbc.sql("SELECT " + REFERENCE_COLUMNS
                                        + " WHERE r.commit_id = ? AND r.file_id = ? ORDER BY r.line, r.col, r.rowid")
                                .params(c, f)
                                .query(REFERENCE)
                                .list()))
                .orElse(List.of());
    }

    @Override
    public List<SymbolFact> symbolsIn(CommitSha commit, RepoPath path) {
        return ready(commit)
                .flatMap(c -> fileId(c, path)
                        .map(f -> jdbc.sql("SELECT " + SYMBOL_COLUMNS + """
                                 WHERE s.commit_id = ? AND s.file_id = ?
                                ORDER BY s.start_line, s.start_col, s.end_line DESC, s.end_col DESC""")
                                .params(c, f)
                                .query(SYMBOL)
                                .list()))
                .orElse(List.of());
    }

    @Override
    public Stream<SymbolFact> symbols(CommitSha commit) {
        return ready(commit)
                .map(c -> paged(
                        "SELECT " + SYMBOL_COLUMNS.replace("FROM symbol s", "FROM symbol s NOT INDEXED")
                                + " WHERE s.commit_id = ? AND s.rowid > ?"
                                + " ORDER BY s.rowid LIMIT ?",
                        List.of(c),
                        SYMBOL))
                .orElseGet(Stream::empty);
    }

    @Override
    public Stream<ReferenceFact> references(CommitSha commit) {
        return ready(commit)
                .map(c -> paged(
                        "SELECT " + REFERENCE_COLUMNS.replace("FROM reference r", "FROM reference r NOT INDEXED")
                                + " WHERE r.commit_id = ? AND r.rowid > ?"
                                + " ORDER BY r.rowid LIMIT ?",
                        List.of(c),
                        REFERENCE))
                .orElseGet(Stream::empty);
    }

    /** The references of the given kinds, filtered by the query, so rows of other kinds are never joined or read. */
    @Override
    public Stream<ReferenceFact> references(CommitSha commit, Set<ReferenceKind> kinds) {
        if (kinds.isEmpty()) {
            return Stream.empty();
        }
        List<String> names = kinds.stream().map(ReferenceKind::name).sorted().toList();
        String marks = String.join(", ", Collections.nCopies(names.size(), "?"));
        return ready(commit)
                .map(c -> {
                    List<Object> leading = new ArrayList<>();
                    leading.add(c);
                    leading.addAll(names);
                    return paged(
                            "SELECT " + REFERENCE_COLUMNS.replace("FROM reference r", "FROM reference r NOT INDEXED")
                                    + " WHERE r.commit_id = ? AND r.kind IN (" + marks + ") AND r.rowid > ?"
                                    + " ORDER BY r.rowid LIMIT ?",
                            leading,
                            REFERENCE);
                })
                .orElseGet(Stream::empty);
    }

    @Override
    public List<SymbolFact> search(CommitSha commit, String query, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        String q = query.toLowerCase(Locale.ROOT);
        return ready(commit)
                .map(c -> jdbc.sql("SELECT " + SYMBOL_COLUMNS + """
                                 WHERE s.commit_id = ?
                                  AND (instr(lower(s.simple_name), ?) > 0 OR instr(lower(n.value), ?) > 0)
                                ORDER BY CASE WHEN lower(s.simple_name) = ? THEN 0
                                              WHEN instr(lower(s.simple_name), ?) = 1 THEN 1
                                              ELSE 2 END, n.value
                                LIMIT ?""")
                        .params(c, q, q, q, q, limit)
                        .query(SYMBOL)
                        .list())
                .orElse(List.of());
    }

    @Override
    public List<ReferenceFact> referencesTo(CommitSha commit, SymbolId id) {
        return ready(commit)
                .flatMap(c -> nameId(c, id)
                        .map(n -> jdbc.sql("SELECT " + REFERENCE_COLUMNS
                                        + " WHERE r.commit_id = ? AND r.target_id = ? ORDER BY f.path, r.line, r.col")
                                .params(c, n)
                                .query(REFERENCE)
                                .list()))
                .orElse(List.of());
    }

    /** Whether a commit has a reference to a name: one probe of the index, no row read or sorted. */
    static final String REFERENCED = "SELECT EXISTS (SELECT 1 FROM reference WHERE commit_id = ? AND target_id = ?)";

    @Override
    public boolean isReferenced(CommitSha commit, SymbolId id) {
        return ready(commit)
                .flatMap(c -> nameId(c, id)
                        .map(n -> jdbc.sql(REFERENCED)
                                .params(c, n)
                                .query(Boolean.class)
                                .single()))
                .orElse(false);
    }

    /** {@link #referencesTo(CommitSha, SymbolId)} cut in the query, so a hot symbol's references are never all read. */
    @Override
    public List<ReferenceFact> referencesTo(CommitSha commit, SymbolId id, int limit) {
        if (limit < 1) {
            return List.of();
        }
        return ready(commit)
                .flatMap(c -> nameId(c, id)
                        .map(n -> jdbc.sql("SELECT " + REFERENCE_COLUMNS
                                        + " WHERE r.commit_id = ? AND r.target_id = ? ORDER BY f.path, r.line, r.col"
                                        + " LIMIT ?")
                                .params(c, n, limit)
                                .query(REFERENCE)
                                .list()))
                .orElse(List.of());
    }

    /**
     * Methods with one of the annotations. The query keeps the methods whose annotations mention a name, then each
     * is matched by simple name, so {@code Test} never matches {@code TestInstance}.
     */
    @Override
    public List<SymbolFact> methodsAnnotated(CommitSha commit, Set<String> simpleNames) {
        if (simpleNames.isEmpty()) {
            return List.of();
        }
        List<String> names = simpleNames.stream().sorted().toList();
        String mentions = String.join(" OR ", Collections.nCopies(names.size(), "instr(s.annotations, ?) > 0"));
        return ready(commit)
                .map(c -> {
                    List<Object> params = new ArrayList<>();
                    params.add(c);
                    params.addAll(names);
                    return jdbc
                            .sql("SELECT " + SYMBOL_COLUMNS + " WHERE s.commit_id = ? AND s.kind = 'METHOD' AND ("
                                    + mentions + ") ORDER BY n.value")
                            .params(params)
                            .query(SYMBOL)
                            .list()
                            .stream()
                            .filter(s -> s.annotations().stream()
                                    .anyMatch(a -> simpleNames.contains(a.substring(a.lastIndexOf('.') + 1))))
                            .toList();
                })
                .orElse(List.of());
    }

    @Override
    public List<ReferenceFact> referencesFrom(CommitSha commit, SymbolId id) {
        return ready(commit)
                .flatMap(c -> nameId(c, id)
                        .map(n -> jdbc.sql("SELECT " + REFERENCE_COLUMNS
                                        + " WHERE r.commit_id = ? AND r.from_id = ? ORDER BY f.path, r.line, r.col")
                                .params(c, n)
                                .query(REFERENCE)
                                .list()))
                .orElse(List.of());
    }

    @Override
    public Set<SymbolId> overriddenBy(CommitSha commit, SymbolId id) {
        return overrideEdges(commit, id, "overridden_id", "symbol_id");
    }

    @Override
    public Set<SymbolId> overrides(CommitSha commit, SymbolId id) {
        return overrideEdges(commit, id, "symbol_id", "overridden_id");
    }

    private Set<SymbolId> overrideEdges(CommitSha commit, SymbolId id, String byColumn, String resultColumn) {
        return ready(commit)
                .flatMap(c -> nameId(c, id)
                        .map(n -> jdbc.sql("SELECT r.value FROM override o"
                                        + " JOIN name r ON r.commit_id = o.commit_id AND r.id = o." + resultColumn
                                        + " WHERE o.commit_id = ? AND o." + byColumn + " = ?")
                                .params(c, n)
                                .query((rs, i) -> SymbolId.of(rs.getString(1)))
                                .set()))
                .map(Set::copyOf)
                .orElse(Set.of());
    }

    @Override
    public List<EntryPointFact> entryPoints(CommitSha commit) {
        return ready(commit)
                .map(c -> jdbc.sql("""
                                SELECT n.value, e.kind, e.display_name, e.cross_cutting, e.detail FROM entry_point e
                                JOIN name n ON n.commit_id = e.commit_id AND n.id = e.symbol_id
                                WHERE e.commit_id = ? ORDER BY e.seq""")
                        .param(c)
                        .query((rs, i) -> new EntryPointFact(
                                SymbolId.of(rs.getString(1)),
                                EntryPointKind.valueOf(rs.getString(2)),
                                rs.getString(3),
                                rs.getInt(4) != 0,
                                JSON.readValue(rs.getString(5), new TypeReference<Map<String, String>>() {})))
                        .list())
                .orElse(List.of());
    }

    // Lookups

    private Optional<Long> ready(CommitSha commit) {
        return jdbc.sql("SELECT id FROM commit_index WHERE sha = ? AND status = 'READY'")
                .param(commit.hex())
                .query(Long.class)
                .optional();
    }

    private Optional<Integer> nameId(long commitId, SymbolId id) {
        return jdbc.sql("SELECT id FROM name WHERE commit_id = ? AND value = ?")
                .params(commitId, id.value())
                .query(Integer.class)
                .optional();
    }

    private Optional<Integer> fileId(long commitId, RepoPath path) {
        return jdbc.sql("SELECT id FROM file WHERE commit_id = ? AND path = ?")
                .params(commitId, path.value())
                .query(Integer.class)
                .optional();
    }

    private record Row<T>(long rowId, T value) {}

    /**
     * A stream that reads {@code sql} a page at a time, keyed by rowid. The query takes {@code leading}, then the
     * rowid to start after, then the page size.
     */
    private <T> Stream<T> paged(String sql, List<Object> leading, RowMapper<T> mapper) {
        Spliterator<T> pages = new Spliterators.AbstractSpliterator<>(Long.MAX_VALUE, Spliterator.ORDERED) {
            private final Deque<Row<T>> buffer = new ArrayDeque<>();
            private long after = 0;
            private boolean done;

            @Override
            public boolean tryAdvance(Consumer<? super T> action) {
                if (buffer.isEmpty() && !done) {
                    List<Object> params = new ArrayList<>(leading);
                    params.add(after);
                    params.add(PAGE);
                    List<Row<T>> page = jdbc.sql(sql)
                            .params(params)
                            .query((rs, n) -> new Row<>(rs.getLong("row_id"), mapper.mapRow(rs, n)))
                            .list();
                    buffer.addAll(page);
                    done = page.size() < PAGE;
                    if (!page.isEmpty()) {
                        after = page.getLast().rowId();
                    }
                }
                Row<T> next = buffer.poll();
                if (next == null) {
                    return false;
                }
                action.accept(next.value());
                return true;
            }
        };
        return StreamSupport.stream(pages, false);
    }

    // Mapping

    private static SymbolFact symbol(ResultSet rs, int n) throws SQLException {
        String modifiers = rs.getString("modifiers");
        String annotations = rs.getString("annotations");
        int nameLine = rs.getInt("name_line");
        return new SymbolFact(
                SymbolId.of(rs.getString("id")),
                SymbolKind.valueOf(rs.getString("kind")),
                rs.getString("simple_name"),
                rs.getString("signature"),
                Optional.ofNullable(rs.getString("javadoc")),
                new SourceLocation(
                        RepoPath.of(rs.getString("path")),
                        LineRange.of(rs.getInt("start_line"), rs.getInt("end_line"))),
                new NamePosition(nameLine, rs.getInt("name_col"), rs.getInt("name_end_col")),
                Optional.ofNullable(rs.getString("enclosing")).map(SymbolId::of),
                modifiers.isEmpty() ? Set.of() : Set.copyOf(Arrays.asList(modifiers.split(" "))),
                annotations.isEmpty() ? List.of() : List.of(annotations.split("\n")));
    }

    private static ReferenceFact reference(ResultSet rs, int n) throws SQLException {
        return new ReferenceFact(
                SymbolId.of(rs.getString("from_id")),
                SymbolId.of(rs.getString("target")),
                ReferenceKind.valueOf(rs.getString("kind")),
                RepoPath.of(rs.getString("path")),
                rs.getInt("line"),
                rs.getInt("col"),
                rs.getInt("end_line"),
                rs.getInt("end_col"),
                Confidence.valueOf(rs.getString("confidence")));
    }
}
