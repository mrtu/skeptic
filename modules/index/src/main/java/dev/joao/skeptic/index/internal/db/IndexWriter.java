package dev.joao.skeptic.index.internal.db;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.internal.extract.FactSink;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes one commit's facts to {@code index.db} in batches, each in its own short transaction, so readers of other
 * commits wait at most one batch for the single connection. Batches are written on a writer thread while JDT binds
 * the next units, with at most one batch in flight. Symbol ids are interned per commit. Rows of a commit that
 * is still indexing are invisible to {@code SqliteCodeFacts}, which only reads ready commits.
 *
 * <p>Not thread-safe: JDT calls {@code acceptAST} on one thread. The writer thread only sees finished batches.
 */
public final class IndexWriter implements FactSink, AutoCloseable {

    /** Rows buffered before a flush. */
    static final int BATCH = 20_000;

    /** Compile errors kept per commit. The count stays exact. */
    public static final int MAX_COMPILE_ERRORS = 20_000;

    private final DataSource dataSource;
    private final long commitId;
    private final Map<String, Integer> names = new HashMap<>();
    private final Map<RepoPath, Integer> files = new HashMap<>();
    private final JsonMapper json = JsonMapper.builder().build();

    private final ExecutorService writer = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "index-writer");
        thread.setDaemon(true);
        return thread;
    });
    private Batch batch = new Batch();
    private @Nullable Future<?> inFlight;
    private int entryPoints;
    private int compileErrors;

    public IndexWriter(DataSource dataSource, long commitId) {
        this.dataSource = dataSource;
        this.commitId = commitId;
    }

    @Override
    public void symbol(SymbolFact fact, int startColumn, int endColumn) {
        batch.symbols.add(new @Nullable Object[] {
            commitId,
            name(fact.id()),
            fact.kind().name(),
            fact.name(),
            fact.signature(),
            fact.javadoc().orElse(null),
            file(fact.location().path()),
            fact.location().lines().start(),
            startColumn,
            fact.location().lines().end(),
            endColumn,
            fact.namePosition().line(),
            fact.namePosition().column(),
            fact.namePosition().endColumn(),
            fact.enclosing().map(this::name).orElse(null),
            String.join(" ", fact.modifiers()),
            String.join("\n", fact.annotations())
        });
        added();
    }

    @Override
    public void reference(ReferenceFact fact) {
        batch.references.add(new @Nullable Object[] {
            commitId,
            name(fact.from()),
            name(fact.target()),
            fact.kind().name(),
            file(fact.path()),
            fact.line(),
            fact.column(),
            fact.endLine(),
            fact.endColumn(),
            fact.confidence().name()
        });
        added();
    }

    @Override
    public void override(SymbolId symbol, SymbolId overridden) {
        batch.overrides.add(new @Nullable Object[] {commitId, name(symbol), name(overridden)});
        added();
    }

    @Override
    public void entryPoint(EntryPointFact fact) {
        batch.entryPoints.add(new @Nullable Object[] {
            commitId,
            entryPoints++,
            name(fact.symbol()),
            fact.kind().name(),
            fact.displayName(),
            fact.crossCutting() ? 1 : 0,
            json.writeValueAsString(new TreeMap<>(fact.detail()))
        });
        added();
    }

    @Override
    public void compileError(RepoPath path, int line, String message) {
        if (compileErrors++ < MAX_COMPILE_ERRORS) {
            batch.errors.add(new @Nullable Object[] {commitId, file(path), line, message});
            added();
        }
    }

    /** Compile errors seen, including those over {@link #MAX_COMPILE_ERRORS}. */
    public int compileErrors() {
        return compileErrors;
    }

    /** Registers a file up front, so files without symbols still have an id. */
    public void registerFile(RepoPath path) {
        file(path);
        added();
    }

    /** Writes whatever is buffered and waits until every batch is stored. */
    public void flush() {
        handOff();
        awaitInFlight();
    }

    /**
     * Waits for a batch in flight, so nothing writes after the caller moves on (for example to drop a failed run's
     * rows), then stops the writer thread. Rows not yet handed off are dropped.
     */
    @Override
    public void close() {
        try {
            awaitInFlight();
        } catch (IllegalStateException e) {
            // The run is already failing, and its caller reports the first error
        } finally {
            writer.shutdown();
        }
    }

    /** Gives the current batch to the writer thread, after the previous one is stored, so at most two are held. */
    private void handOff() {
        if (batch.size == 0) {
            return;
        }
        awaitInFlight();
        Batch full = batch;
        batch = new Batch();
        inFlight = writer.submit(() -> write(full));
    }

    private void awaitInFlight() {
        Future<?> previous = inFlight;
        if (previous == null) {
            return;
        }
        inFlight = null;
        try {
            previous.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while writing index rows", e);
        } catch (ExecutionException e) {
            Throwable cause = Objects.requireNonNullElse(e.getCause(), e);
            throw new IllegalStateException("Cannot write index rows: " + cause.getMessage(), cause);
        }
    }

    private void write(Batch rows) {
        try (Connection connection = dataSource.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                insert(connection, "INSERT INTO name (commit_id, id, value) VALUES (?, ?, ?)", rows.names);
                insert(connection, "INSERT INTO file (commit_id, id, path) VALUES (?, ?, ?)", rows.files);
                insert(
                        connection,
                        "INSERT OR IGNORE INTO symbol (commit_id, name_id, kind, simple_name, signature, javadoc,"
                                + " file_id, start_line, start_col, end_line, end_col, name_line, name_col,"
                                + " name_end_col, enclosing_id, modifiers, annotations)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        rows.symbols);
                insert(
                        connection,
                        "INSERT INTO reference (commit_id, from_id, target_id, kind, file_id, line, col, end_line,"
                                + " end_col, confidence) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        rows.references);
                insert(
                        connection,
                        "INSERT OR IGNORE INTO override (commit_id, symbol_id, overridden_id) VALUES (?, ?, ?)",
                        rows.overrides);
                insert(
                        connection,
                        "INSERT INTO entry_point (commit_id, seq, symbol_id, kind, display_name, cross_cutting,"
                                + " detail) VALUES (?, ?, ?, ?, ?, ?, ?)",
                        rows.entryPoints);
                insert(
                        connection,
                        "INSERT INTO compile_error (commit_id, file_id, line, message) VALUES (?, ?, ?, ?)",
                        rows.errors);
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                connection.rollback();
                throw e;
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    /** Rows waiting to be written, one list per table. */
    private static final class Batch {
        final List<@Nullable Object[]> names = new ArrayList<>();
        final List<@Nullable Object[]> files = new ArrayList<>();
        final List<@Nullable Object[]> symbols = new ArrayList<>();
        final List<@Nullable Object[]> references = new ArrayList<>();
        final List<@Nullable Object[]> overrides = new ArrayList<>();
        final List<@Nullable Object[]> entryPoints = new ArrayList<>();
        final List<@Nullable Object[]> errors = new ArrayList<>();
        int size;
    }

    private static void insert(Connection connection, String sql, List<@Nullable Object[]> rows) throws SQLException {
        if (rows.isEmpty()) {
            return;
        }
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (@Nullable Object[] row : rows) {
                for (int i = 0; i < row.length; i++) {
                    Object value = row[i];
                    if (value == null) {
                        statement.setNull(i + 1, Types.NULL);
                    } else {
                        statement.setObject(i + 1, value);
                    }
                }
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void added() {
        if (++batch.size >= BATCH) {
            handOff();
        }
    }

    private int name(SymbolId id) {
        Integer existing = names.get(id.value());
        if (existing != null) {
            return existing;
        }
        int n = names.size() + 1;
        names.put(id.value(), n);
        batch.names.add(new @Nullable Object[] {commitId, n, id.value()});
        return n;
    }

    private int file(RepoPath path) {
        Integer existing = files.get(path);
        if (existing != null) {
            return existing;
        }
        int n = files.size() + 1;
        files.put(path, n);
        batch.files.add(new @Nullable Object[] {commitId, n, path.value()});
        return n;
    }
}
